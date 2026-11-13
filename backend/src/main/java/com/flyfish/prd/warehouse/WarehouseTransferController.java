package com.flyfish.prd.warehouse;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 「取货到卡」端点（契约 §31.4 第 5 行D34）：**1 个端点**。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/warehouse/items/{warehouseItemId}/to-character` | 玩家本人 |
 *
 * ## 权限：只有 `PLAYER`
 *
 * 店家的「发放入库」在 {@code WarehouseController}（SHOP_OR_ADMIN），这里是**玩家把自己的仓库物品
 * 取到自己卡上**，所以挂 `@PreAuthorize("hasRole('PLAYER')")`：非 PLAYER 调用 → `40300`
 * （§31.3 明文）。「是不是自己的仓库行」由服务层判（`40420`，不暴露该行是否存在）。
 *
 * ## 为什么单独一个控制器
 *
 * 仓库的 4 个管理 / 查询端点是 backend-a 的 `WarehouseController`；本类是另一条权限轴
 * （玩家本人）与另一条数据流（仓库 → 角色卡），分开写免得同一控制器里混两套权限。
 * 两个控制器共用 `/api/warehouse` 前缀不冲突：`items/{warehouseItemId}/to-character` 是
 * **字面段 + 4 段**，与 `{userId}/items` 的 3 段不会相互匹配。
 */
@RestController
@RequestMapping("/api/warehouse")
public class WarehouseTransferController {

    private final WarehouseTransferService transferService;

    public WarehouseTransferController(WarehouseTransferService transferService) {
        this.transferService = transferService;
    }

    /**
     * 取货到卡 `{characterId, quantity}`：从本人仓库的一行取出若干件加到本人角色卡上。
     *
     * <p>查询参数 `campaignId`（可选，D122 第二部分 / 契约 §91.9）：**战役上下文**。
     * 角色卡在未结束战役里 ACTIVE 时，只有带匹配的 `campaignId` 才放行（战役桌面里取货）；
     * 不带 = 战役外的管理界面 → `40960`。
     *
     * <p>响应 = `CharacterItemsView`（与 `GET /api/characters/{id}/items` 同形状）。
     */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/items/{warehouseItemId}/to-character")
    public ApiResponse<ItemDtos.CharacterItemsView> toCharacter(
            @PathVariable String warehouseItemId,
            @RequestParam(required = false) String campaignId,
            @RequestBody ItemDtos.TakeOutToCharacterRequest request) {
        return ApiResponse.ok(transferService.toCharacter(
                CurrentUser.id(), warehouseItemId, request, campaignId));
    }
}
