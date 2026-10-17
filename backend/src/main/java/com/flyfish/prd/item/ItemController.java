package com.flyfish.prd.item;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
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
 * 物品定义接口（契约 §26.2，批次 18）。6 个端点：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/items` | 登录（默认只出启用项；管理员可看停用项） |
 * | GET | `/api/items/{itemId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/items` | **管理员** |
 * | PUT | `/api/items/{itemId}` | **管理员** |
 * | POST | `/api/items/{itemId}/enable` `/disable` | **管理员** |
 *
 * 权限分工的口径（§26.1）：物品定义是**全局库**，没有归属列，所以写权限只按角色判
 * （管理员），不存在"只能改自己创建的"这一层——那是角色卡 / 剧本 / 建筑（有归属列的东西）的口径。
 *
 * 读侧只要登录：店家搭 NPC、玩家看自己的东西都要能读到物品名，而 `GET` 不含写能力。
 * 详情**不按状态过滤**（停用物品也可能已挂在角色身上，前端要能显示它是谁）。
 *
 * 管理员判定用 {@code hasRole('ADMIN')} 的既有写法（与 {@code AdminController} /
 * {@code RaceAttrController} 一致）：{@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，
 * 直接写进注解不是 SpEL，会启动即报错。
 */
@RestController
@RequestMapping("/api/items")
public class ItemController {

    private final ItemService itemService;

    public ItemController(ItemService itemService) {
        this.itemService = itemService;
    }

    /**
     * 列表。查询参数两个都可省：
     * `itemType` 取字典 `ITEM_TYPE`（非法值 → `40000`）；
     * `status` 缺省 `ENABLED`，`DISABLED` 是管理员专属（非管理员传它 → `40300`）。
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<ItemDtos.ItemView>> list(
            @RequestParam(required = false) String itemType,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(itemService.list(
                itemType, status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 详情：任意状态；不存在 → `40415`。 */
    @GetMapping("/{itemId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ItemDtos.ItemView> get(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.detail(itemId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ItemDtos.ItemView> create(
            @RequestBody ItemDtos.SaveItemRequest request) {
        return ApiResponse.ok(itemService.create(request));
    }

    @PutMapping("/{itemId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ItemDtos.ItemView> update(
            @PathVariable String itemId,
            @RequestBody ItemDtos.SaveItemRequest request) {
        return ApiResponse.ok(itemService.update(itemId, request));
    }

    @PostMapping("/{itemId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ItemDtos.ItemView> enable(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.enable(itemId));
    }

    @PostMapping("/{itemId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ItemDtos.ItemView> disable(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.disable(itemId));
    }
}
