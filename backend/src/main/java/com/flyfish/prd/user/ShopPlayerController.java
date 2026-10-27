package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 店家侧「玩家仓库」页的名单接口（批次 48 / 契约 §53.4，接口 213 → 214）。
 *
 * 为什么需要它：店家管理本组玩家仓库的后端从批次 24 就有（`WarehouseController` 全部
 * `SHOP_OR_ADMIN` + 组闸），但前端**唯一入口**是「战役详情 → 成员行 → 仓库」——
 * 看不到不在本战役里的本组玩家。本端点只解决「列出名单」这一件事。
 *
 * ## 与 `GET /api/players` 的分工（别合并）
 *
 * | | `GET /api/players` | `GET /api/shop/players`（本端点） |
 * |---|---|---|
 * | 用途 | 选人搜索（转让卡 / 拉人） | 本组玩家**完整名单** |
 * | 调用者 | 登录即可（玩家也要用） | `SHOP_OR_ADMIN`（玩家 `40300`） |
 * | 关键字 / 分页 | 关键字必填、最多 20 条 | **都不收** |
 *
 * ## 口径
 *
 * - 可见范围：管理员 → 全部 `PLAYER`；店家（有组）→ 同组；店家（无组）→ 仅无组 `PLAYER`
 *   （**不返回全部**）。判定只有一处：{@link UserService#listPlayersOfCallerGroup}。
 * - 出参形状**沿用** {@link UserDtos.PlayerBriefView} 的 3 字段（`userId` / `loginName` / `nickname`），
 *   **不新增 DTO**：不返回手机号 / 状态 / 组名，与 `GET /api/players` 同一条隐私口径。
 * - 排序：`created_at` 倒序、`user_id` 升序（确定性），同样由服务层 / 仓储方方法名钉住。
 * - 本端点**只读**：仓库的写动作仍走既有 `PUT /api/warehouse/{userId}/capacity` 与
 *   `POST /api/warehouse/{userId}/items`（组闸不变）。
 */
@RestController
@RequestMapping("/api/shop/players")
public class ShopPlayerController {

    private final UserService userService;

    public ShopPlayerController(UserService userService) {
        this.userService = userService;
    }

    /** 名单：不分页、不收关键字；玩家调用 → `40300`，匿名 → `40100`（方法级角色 + 全局认证链）。 */
    @GetMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<UserDtos.PlayerBriefView>> list() {
        return ApiResponse.ok(userService.listPlayersOfCallerGroup(CurrentUser.id()).stream()
                .map(UserDtos.PlayerBriefView::of)
                .toList());
    }
}
