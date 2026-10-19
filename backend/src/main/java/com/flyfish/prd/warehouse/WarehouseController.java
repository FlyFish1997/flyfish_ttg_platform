package com.flyfish.prd.warehouse;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仓库接口（批次 24 / D34，契约 §31.4）。本类 4 个端点，前缀 **`/api/warehouse`**：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/warehouse` | 玩家本人（`hasRole('PLAYER')`） |
 * | GET | `/api/warehouse/{userId}` | 店家（本组）/ 管理员（`Roles.SHOP_OR_ADMIN` + 服务层组闸） |
 * | PUT | `/api/warehouse/{userId}/capacity` | 店家（本组）/ 管理员 |
 * | POST | `/api/warehouse/{userId}/items` | 店家（本组）/ 管理员（发放） |
 *
 * 第 5 个端点 `POST /api/warehouse/items/{warehouseItemId}/to-character`（取货到卡）在
 * {@code WarehouseTransferController}（另一个成员负责），路径段数与这里的 `/{userId}/items`
 * 不同，路由不冲突。
 *
 * **两道权限轴分开**：
 * - 玩家本人端点用**方法级角色**（`hasRole('PLAYER')`）——库里没有「玩家只能看自己仓库」之外的归属轴，
 *   而 `GET /api/warehouse` 不看路径参数，调用者的 `user_id` 直接来自令牌（{@link CurrentUser#id()}），
 *   所以不存在"传别人的 id 看别人的仓库"的口子。
 * - 店家 / 管理员端点用 {@link Roles#SHOP_OR_ADMIN}（管理员是特殊的店家），**组闸在服务层**：
 *   角色能表达"是不是店家"，表达不了"是不是这个玩家的组"（§31.3），所以
 *   {@link WarehouseService#requireManagedPlayer} 是那道闸的唯一落点。
 */
@RestController
@RequestMapping("/api/warehouse")
public class WarehouseController {

    private final WarehouseService warehouseService;

    public WarehouseController(WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    /** 玩家本人仓库明细 `{warehouseId, userId, capacity, usedVolume, items[]}`（首次访问懒建）。 */
    @GetMapping
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<WarehouseDtos.WarehouseView> myWarehouse() {
        return ApiResponse.ok(warehouseService.viewForPlayer(CurrentUser.id()));
    }

    /** 目标玩家仓库摘要 `{userId, capacity, usedVolume}`（店家限本组，管理员不限组）。 */
    @GetMapping("/{userId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WarehouseDtos.WarehouseSummary> summary(@PathVariable String userId) {
        warehouseService.requireManagedPlayer(CurrentUser.id(), isAdmin(), userId);
        return ApiResponse.ok(warehouseService.summaryForPlayer(userId));
    }

    /** 调整容量 `{capacity}`：0~999、不得低于已占（`40926`），每次写 1 行操作日志。 */
    @PutMapping("/{userId}/capacity")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WarehouseDtos.WarehouseSummary> adjustCapacity(
            @PathVariable String userId,
            @RequestBody(required = false) WarehouseDtos.AdjustCapacityRequest request) {
        // 冻结的服务签名收 int：缺失 / 为 null 在控制器翻成 40000，不让拆箱 NPE 掉成 50000
        if (request == null || request.capacity() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "capacity 必填");
        }
        return ApiResponse.ok(warehouseService.adjustCapacity(
                CurrentUser.id(), isAdmin(), userId, request.capacity()));
    }

    /** 发放物品 `{itemId, quantity}`：可堆叠合并单行、超容量 `40017`；响应 = 目标摘要。 */
    @PostMapping("/{userId}/items")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WarehouseDtos.WarehouseSummary> grant(
            @PathVariable String userId,
            @RequestBody(required = false) WarehouseDtos.GrantItemRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(warehouseService.grant(
                CurrentUser.id(), isAdmin(), userId, request.itemId(), request.quantity()));
    }

    /** 当前调用方是不是管理员（组闸对管理员不生效，§31.3）。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
