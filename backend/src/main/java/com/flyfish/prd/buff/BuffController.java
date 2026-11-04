package com.flyfish.prd.buff;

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
 * 增减益定义接口（批次 71 / D74，契约 §70.3）。6 个端点，接口数 239 → 245：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/buffs` | 登录（默认只出启用项；**按组过滤**，店家 / 管理员可传 `status=DISABLED`） |
 * | GET | `/api/buffs/{buffId}` | 登录（**按组过滤**；范围外与不存在一样都是 `40432`） |
 * | POST | `/api/buffs` | `SHOP_OR_ADMIN`（创建者 = 调用者） |
 * | PUT | `/api/buffs/{buffId}` | `SHOP_OR_ADMIN`（管理员放行，店家只能改自己创建的） |
 * | POST | `/api/buffs/{buffId}/enable` `/disable` | 同上 |
 *
 * 权限分工（契约 §70.3 / 业务规则契约 §28 R1）：增减益定义是**全局库**，但加了归属列
 * `T_BUFF.creator_id`——所以写权限是**角色 + 归属**两层：角色由本类的方法注解判
 * （`Roles.SHOP_OR_ADMIN`，玩家 `40300`），归属由 {@link BuffService#update} /
 * {@link BuffService#enable} / {@link BuffService#disable} 判（店家改别人创建的 → `40302`）。
 * 读侧的按组可见范围在 {@link BuffService#list} / {@link BuffService#detail}，
 * 判定唯一实现是 {@link BuffVisibility}。
 *
 * 归属与可见范围的**入参来源**只有这里：`CurrentUser.id()`（调用者）与
 * `Roles.ADMIN.equals(CurrentUser.type())`（是否管理员）。请求体里没有 `creatorId`，
 * 所以客户端传不了别人的归属。
 *
 * 本类**不碰**地图挂靠（§70.6）与战役施加（§70.7）：那两个入口分别落在 map / campaignbuff 模块，
 * 组闸 {@link BuffGroupGate} 由地图模块调用。这样本包只承载「定义层」一件事。
 */
@RestController
@RequestMapping("/api/buffs")
public class BuffController {

    private final BuffService buffService;

    public BuffController(BuffService buffService) {
        this.buffService = buffService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是店家 / 管理员的能力（玩家 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<BuffDtos.BuffView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(buffService.list(status, CurrentUser.id(), isAdmin()));
    }

    /** 详情：任意状态；**范围外与不存在一样都是 `40432`**（契约 §70.5）。响应带 `effects`。 */
    @GetMapping("/{buffId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<BuffDtos.BuffView> get(@PathVariable String buffId) {
        return ApiResponse.ok(buffService.detail(buffId, CurrentUser.id(), isAdmin()));
    }

    /** 新建：`creator_id` 取令牌里的调用者，**请求体里没有这一项**。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuffDtos.BuffView> create(
            @RequestBody BuffDtos.SaveBuffRequest request) {
        return ApiResponse.ok(buffService.create(CurrentUser.id(), request));
    }

    /** 改名称 / 描述 / 类别 / 持续回合 / 效果说明 / 效果行（整体替换）；管理员放行，店家只能改自己创建的。 */
    @PutMapping("/{buffId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuffDtos.BuffView> update(
            @PathVariable String buffId,
            @RequestBody BuffDtos.SaveBuffRequest request) {
        return ApiResponse.ok(buffService.update(
                buffId, CurrentUser.id(), isAdmin(), request));
    }

    /** 启用：归属判定同 PUT。 */
    @PostMapping("/{buffId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuffDtos.BuffView> enable(@PathVariable String buffId) {
        return ApiResponse.ok(buffService.enable(buffId, CurrentUser.id(), isAdmin()));
    }

    /** 停用：归属判定同 PUT。停用 = 不能新施加 / 新挂靠，已存在的行照原回合数走完（§70.4 第 6 条）。 */
    @PostMapping("/{buffId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuffDtos.BuffView> disable(@PathVariable String buffId) {
        return ApiResponse.ok(buffService.disable(buffId, CurrentUser.id(), isAdmin()));
    }

    /** 是否管理员：只有它决定「归属判定的管理员放行」与「列表不过滤」这两支。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
