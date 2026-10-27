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
 * 物品定义接口（契约 §26.2，批次 18；批次 48 起写权限下放给店家）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/items` | 登录（默认只出启用项；店家 / 管理员可传 `status=DISABLED`） |
 * | GET | `/api/items/{itemId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/items` | `SHOP_OR_ADMIN`（创建者 = 调用者） |
 * | PUT | `/api/items/{itemId}` | `SHOP_OR_ADMIN`（管理员全部；店家只能改自己创建的） |
 * | POST | `/api/items/{itemId}/enable` `/disable` | 同上 |
 *
 * 权限分工的口径（批次 48 / 契约 §53.3）：物品定义仍是**全局库**（谁能读、能发、能定价都不变），
 * 但批次 48 加了归属列 `T_ITEM.creator_id`——所以写权限是**角色 + 归属**两层：
 * 角色由本类的方法注解判（`Roles.SHOP_OR_ADMIN`，玩家 `40300`），归属由
 * {@link ItemService#update}/{@link ItemService#enable}/{@link ItemService#disable} 判
 * （店家改别人创建的历史物品 → `40302`）。
 *
 * 归属判定的**入参来源**只有这里：`CurrentUser.id()`（调用者）与
 * `Roles.ADMIN.equals(CurrentUser.type())`（是否管理员）。请求体里没有 `creatorId`
 * （{@code SaveItemRequest} 不变），所以客户端传不了别人的归属（§53.10）。
 *
 * 读侧只要登录：店家搭 NPC、玩家看自己的东西都要能读到物品名，而 `GET` 不含写能力。
 * 详情**不按状态过滤**（停用物品也可能已挂在角色身上，前端要能显示它是谁）。
 *
 * 管理员判定用 {@code hasRole('ADMIN')} 的既有写法（与 {@code AdminController} /
 * {@code RaceAttrController} 一致）：{@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，
 * 直接写进注解不是 SpEL，会启动即报错。店家 / 管理员统一用 {@link Roles#SHOP_OR_ADMIN}
 * （管理员是特殊的店家，跨表决策 24）。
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
     * `status` 缺省 `ENABLED`；`DISABLED` 是店家 / 管理员的能力（批次 48 放宽，玩家仍 `40300`）。
     *
     * `canManage` 的实参刻意用 {@link CurrentUser#isShop()}：它正是「店家或管理员」的定义
     * （管理员算店家），与写入口的 {@code SHOP_OR_ADMIN} 是同一个口径。
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<ItemDtos.ItemView>> list(
            @RequestParam(required = false) String itemType,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(itemService.list(itemType, status, CurrentUser.isShop()));
    }

    /** 详情：任意状态；不存在 → `40415`。 */
    @GetMapping("/{itemId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ItemDtos.ItemView> get(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.detail(itemId));
    }

    /** 新建：`creator_id` 取令牌里的调用者，**请求体里没有这一项**。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ItemDtos.ItemView> create(
            @RequestBody ItemDtos.SaveItemRequest request) {
        return ApiResponse.ok(itemService.create(CurrentUser.id(), request));
    }

    /** 修改：管理员放行；店家只能改自己创建的（否则 `40302`）。 */
    @PutMapping("/{itemId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ItemDtos.ItemView> update(
            @PathVariable String itemId,
            @RequestBody ItemDtos.SaveItemRequest request) {
        return ApiResponse.ok(itemService.update(
                itemId, CurrentUser.id(), isAdmin(), request));
    }

    /** 启用：归属判定同 PUT。 */
    @PostMapping("/{itemId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ItemDtos.ItemView> enable(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.enable(itemId, CurrentUser.id(), isAdmin()));
    }

    /** 停用：归属判定同 PUT。 */
    @PostMapping("/{itemId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ItemDtos.ItemView> disable(@PathVariable String itemId) {
        return ApiResponse.ok(itemService.disable(itemId, CurrentUser.id(), isAdmin()));
    }

    /** 是否管理员：只有它决定「归属判定的管理员放行」这一支，不看店家的具体组。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
