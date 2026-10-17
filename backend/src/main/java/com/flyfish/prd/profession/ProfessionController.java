package com.flyfish.prd.profession;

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
 * 职业定义接口（契约 §27.2，批次 20）。6 个端点，与 {@code RaceController} 一一对应：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/professions` | 登录（默认只出启用项；管理员可看停用项） |
 * | GET | `/api/professions/{professionId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/professions` | **管理员** |
 * | PUT | `/api/professions/{professionId}` | **管理员** |
 * | POST | `/api/professions/{professionId}/enable` `/disable` | **管理员** |
 */
@RestController
@RequestMapping("/api/professions")
public class ProfessionController {

    private final ProfessionService professionService;

    public ProfessionController(ProfessionService professionService) {
        this.professionService = professionService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是管理员专属（非管理员 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<ProfessionDtos.ProfessionView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(professionService.list(
                status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 详情：任意状态；不存在 → `40418`。 */
    @GetMapping("/{professionId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ProfessionDtos.ProfessionView> get(@PathVariable String professionId) {
        return ApiResponse.ok(professionService.detail(professionId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionDtos.ProfessionView> create(
            @RequestBody ProfessionDtos.SaveProfessionRequest request) {
        return ApiResponse.ok(professionService.create(request));
    }

    @PutMapping("/{professionId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionDtos.ProfessionView> update(
            @PathVariable String professionId,
            @RequestBody ProfessionDtos.SaveProfessionRequest request) {
        return ApiResponse.ok(professionService.update(professionId, request));
    }

    @PostMapping("/{professionId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionDtos.ProfessionView> enable(@PathVariable String professionId) {
        return ApiResponse.ok(professionService.enable(professionId));
    }

    @PostMapping("/{professionId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionDtos.ProfessionView> disable(@PathVariable String professionId) {
        return ApiResponse.ok(professionService.disable(professionId));
    }
}
