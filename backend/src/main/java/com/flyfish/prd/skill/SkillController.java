package com.flyfish.prd.skill;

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
 * 技能定义接口（契约 §36.3，批次 29）。6 个端点，与 {@code TalentController} 一一对应：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/skills` | 登录（默认只出启用项；管理员可看停用项） |
 * | GET | `/api/skills/{skillId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/skills` | **管理员** |
 * | PUT | `/api/skills/{skillId}` | **管理员**（整体替换，不收 status） |
 * | POST | `/api/skills/{skillId}/enable` `/disable` | **管理员**（幂等） |
 *
 * 与天赋相比多两个消耗字段（`costPointType` / `costAmount`），联动规则见
 * {@link SkillService}；效果同样落 {@code T_ATTR_VALUE}（{@code owner_type = SKILL}）。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillService skillService;

    public SkillController(SkillService skillService) {
        this.skillService = skillService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是管理员专属（非管理员 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<SkillDtos.SkillView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(skillService.list(
                status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 详情：任意状态；不存在 → `40423`。响应带 `effects`。 */
    @GetMapping("/{skillId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<SkillDtos.SkillView> get(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.detail(skillId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SkillDtos.SkillView> create(
            @RequestBody SkillDtos.SaveSkillRequest request) {
        return ApiResponse.ok(skillService.create(request));
    }

    /** 改名称 / 描述 / 类型 / 等级 / 效果 / 消耗（整体替换）；不存在 → `40423`。 */
    @PutMapping("/{skillId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SkillDtos.SkillView> update(
            @PathVariable String skillId,
            @RequestBody SkillDtos.SaveSkillRequest request) {
        return ApiResponse.ok(skillService.update(skillId, request));
    }

    @PostMapping("/{skillId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SkillDtos.SkillView> enable(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.enable(skillId));
    }

    @PostMapping("/{skillId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SkillDtos.SkillView> disable(@PathVariable String skillId) {
        return ApiResponse.ok(skillService.disable(skillId));
    }
}
