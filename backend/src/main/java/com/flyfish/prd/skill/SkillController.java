package com.flyfish.prd.skill;

import com.flyfish.prd.ability.AbilityGrantService;
import com.flyfish.prd.ability.AbilityShopDtos;
import com.flyfish.prd.ability.AbilityTypes;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 技能定义接口（契约 §36.3 / §100.2）。7 个端点，与 {@code TalentController} 一一对应：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/skills` | 登录（默认只出启用项；**按组过滤**，店家 / 管理员可传 `status=DISABLED`） |
 * | GET | `/api/skills/{skillId}` | 登录（**按组过滤**；范围外与不存在一样都是 `40423`） |
 * | POST | `/api/skills` | `SHOP_OR_ADMIN`（创建者 = 调用者） |
 * | PUT | `/api/skills/{skillId}` | `SHOP_OR_ADMIN`（管理员全部；店家只能改自己创建的） |
 * | POST | `/api/skills/{skillId}/enable` `/disable` | 同上 |
 * | POST | `/api/skills/{skillId}/grant` | `SHOP_OR_ADMIN`（发放凭据给玩家，§100） |
 *
 * 权限分工（接口契约 §68.3 / 业务规则契约 §26 R1、R2）：技能定义仍是**全局库**，
 * 但加了归属列 `T_SKILL.creator_id`——所以写权限是**角色 + 归属**两层：
 * 角色由本类的方法注解判（`Roles.SHOP_OR_ADMIN`，玩家 `40300`），归属由
 * {@link SkillService#update} / {@link SkillService#enable} / {@link SkillService#disable} 判
 * （店家改别人创建的 → `40302`）。读侧的按组可见范围在
 * {@link SkillService#list} / {@link SkillService#detail}。
 *
 * 归属与可见范围的**入参来源**只有这里：`CurrentUser.id()`（调用者）与
 * `Roles.ADMIN.equals(CurrentUser.type())`（是否管理员）。请求体里没有 `creatorId`，
 * 所以客户端传不了别人的归属。
 *
 * 与天赋相比多两个消耗字段（`costPointType` / `costAmount`），联动规则见
 * {@link SkillService}；效果同样落 {@code T_ATTR_VALUE}（{@code owner_type = SKILL}）。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillService skillService;
    /** 发放给玩家的写入口（§100.2）：判序全在服务层，控制器只做角色闸与空请求体。 */
    private final AbilityGrantService abilityGrantService;

    public SkillController(SkillService skillService,
                           AbilityGrantService abilityGrantService) {
        this.skillService = skillService;
        this.abilityGrantService = abilityGrantService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是店家 / 管理员的能力（玩家 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<SkillDtos.SkillView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(skillService.list(status, CurrentUser.id(), isAdmin()));
    }

    /** 详情：任意状态；**范围外与不存在一样都是 `40423`**（接口契约 §68.4）。响应带 `effects`。 */
    @GetMapping("/{skillId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<SkillDtos.SkillView> get(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.detail(skillId, CurrentUser.id(), isAdmin()));
    }

    /** 新建：`creator_id` 取令牌里的调用者，**请求体里没有这一项**。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<SkillDtos.SkillView> create(
            @RequestBody SkillDtos.SaveSkillRequest request) {
        return ApiResponse.ok(skillService.create(CurrentUser.id(), request));
    }

    /** 改名称 / 描述 / 类型 / 等级 / 效果 / 消耗（整体替换）；管理员放行，店家只能改自己创建的。 */
    @PutMapping("/{skillId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<SkillDtos.SkillView> update(
            @PathVariable String skillId,
            @RequestBody SkillDtos.SaveSkillRequest request) {
        return ApiResponse.ok(skillService.update(
                skillId, CurrentUser.id(), isAdmin(), request));
    }

    /** 启用：归属判定同 PUT。 */
    @PostMapping("/{skillId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<SkillDtos.SkillView> enable(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.enable(skillId, CurrentUser.id(), isAdmin()));
    }

    /** 停用：归属判定同 PUT。 */
    @PostMapping("/{skillId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<SkillDtos.SkillView> disable(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.disable(skillId, CurrentUser.id(), isAdmin()));
    }

    /**
     * 发放给玩家（接口契约 §100.2 / §100.3、业务规则 §52）：请求 `{playerIds}`，回执
     * `GrantToPlayersView`。判序（可见 → 启用 → 形状 → 目标 → 组 → 组闸 → 重复跳过 → 建凭据）
     * 全在 {@link AbilityGrantService#grantToPlayers}，控制器只做角色闸与空请求体（`40000`）。
     */
    @PostMapping("/{skillId}/grant")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityShopDtos.GrantToPlayersView> grant(
            @PathVariable String skillId,
            @RequestBody(required = false) AbilityShopDtos.GrantToPlayersRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(abilityGrantService.grantToPlayers(
                CurrentUser.id(), isAdmin(), AbilityTypes.SKILL, skillId,
                request.playerIds()));
    }

    /** 是否管理员：只有它决定「归属判定的管理员放行」与「列表不过滤」这两支。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
