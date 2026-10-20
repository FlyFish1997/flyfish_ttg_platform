package com.flyfish.prd.talent;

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
 * 天赋定义接口（契约 §36.3，批次 29）。6 个端点：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/talents` | 登录（默认只出启用项；管理员可看停用项） |
 * | GET | `/api/talents/{talentId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/talents` | **管理员** |
 * | PUT | `/api/talents/{talentId}` | **管理员**（整体替换，不收 status） |
 * | POST | `/api/talents/{talentId}/enable` `/disable` | **管理员**（幂等） |
 *
 * 读侧只要登录：建卡 / 角色面板要拿天赋下拉，而 `GET` 不含写能力。
 * 详情**不按状态过滤**（停用天赋可能已被旧卡引用，前端要能显示它是谁）。
 *
 * 管理员判定用 {@code hasRole('ADMIN')} 的既有写法（与 {@code ItemController} /
 * {@code RaceController} 一致）：{@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，
 * 直接写进注解不是 SpEL，会启动即报错。
 *
 * 效果的读写都在 {@link TalentService}：`effects` 落 {@code T_ATTR_VALUE}
 * （{@code owner_type = TALENT}），本批只存不算（§36.6 效力边界 ③）。
 */
@RestController
@RequestMapping("/api/talents")
public class TalentController {

    private final TalentService talentService;

    public TalentController(TalentService talentService) {
        this.talentService = talentService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是管理员专属（非管理员 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<TalentDtos.TalentView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(talentService.list(
                status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 详情：任意状态；不存在 → `40422`。响应带 `effects`。 */
    @GetMapping("/{talentId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<TalentDtos.TalentView> get(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.detail(talentId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<TalentDtos.TalentView> create(
            @RequestBody TalentDtos.SaveTalentRequest request) {
        return ApiResponse.ok(talentService.create(request));
    }

    /** 改名称 / 描述 / 类型 / 等级 / 效果说明 / 效果（整体替换）；不存在 → `40422`。 */
    @PutMapping("/{talentId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<TalentDtos.TalentView> update(
            @PathVariable String talentId,
            @RequestBody TalentDtos.SaveTalentRequest request) {
        return ApiResponse.ok(talentService.update(talentId, request));
    }

    @PostMapping("/{talentId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<TalentDtos.TalentView> enable(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.enable(talentId));
    }

    @PostMapping("/{talentId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<TalentDtos.TalentView> disable(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.disable(talentId));
    }
}
