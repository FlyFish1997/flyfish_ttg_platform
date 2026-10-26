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
 *
 * 批次 44（契约 §50.2）在本控制器上再挂 **5 个职业等级经验曲线端点**（接口数 208 → 213）：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/professions/{professionId}/level-exp` | 登录（默认只出启用项；管理员可带 `status=DISABLED` 看停用项，非管理员带 → `40300`） |
 * | POST | `/api/professions/{professionId}/level-exp` | **管理员**（新行一律启用，`levelExpId` 服务端生成） |
 * | PUT | `/api/professions/{professionId}/level-exp/{levelExpId}` | **管理员**（**只改 `requiredExp`**） |
 * | POST | `/api/professions/{professionId}/level-exp/{levelExpId}/enable` `/disable` | **管理员**（幂等） |
 *
 * 曲线**没有删除端点**：§50.1 第 3 条沿「已引用码值不可删」口径，删除一律用停用表达。
 * 职业不存在 → `40418`；曲线行不存在**或不属于路径里的职业** → `40429`。业务判定全在
 * {@link ProfessionService}，控制器只做权限与绑定。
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

    // ---------- 职业等级经验曲线（批次 44，契约 §50.2） ----------

    /** 曲线列表：按 `professionLevel` 升序；默认只出启用项，`DISABLED` 是管理员专属（`40300`）。 */
    @GetMapping("/{professionId}/level-exp")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<ProfessionCurveDtos.ProfessionCurveView>> listCurve(
            @PathVariable String professionId,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(professionService.listCurve(
                professionId, status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 新增一行曲线（管理员）：新行一律启用；同职业同等级已有行 → `40947`。 */
    @PostMapping("/{professionId}/level-exp")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionCurveDtos.ProfessionCurveView> createCurve(
            @PathVariable String professionId,
            @RequestBody ProfessionCurveDtos.SaveProfessionCurveRequest request) {
        return ApiResponse.ok(professionService.createCurve(professionId, request));
    }

    /** 改一行曲线的 `requiredExp`（管理员）：只收 `requiredExp`；行不存在 / 不属于该职业 → `40429`。 */
    @PutMapping("/{professionId}/level-exp/{levelExpId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionCurveDtos.ProfessionCurveView> updateCurve(
            @PathVariable String professionId,
            @PathVariable String levelExpId,
            @RequestBody ProfessionCurveDtos.UpdateProfessionCurveRequest request) {
        return ApiResponse.ok(professionService.updateCurve(professionId, levelExpId, request));
    }

    /** 启用一行曲线（管理员，幂等）。 */
    @PostMapping("/{professionId}/level-exp/{levelExpId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionCurveDtos.ProfessionCurveView> enableCurve(
            @PathVariable String professionId,
            @PathVariable String levelExpId) {
        return ApiResponse.ok(professionService.enableCurve(professionId, levelExpId));
    }

    /** 停用一行曲线（管理员，幂等）：停用 = 该级门槛消失，不是删除。 */
    @PostMapping("/{professionId}/level-exp/{levelExpId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ProfessionCurveDtos.ProfessionCurveView> disableCurve(
            @PathVariable String professionId,
            @PathVariable String levelExpId) {
        return ApiResponse.ok(professionService.disableCurve(professionId, levelExpId));
    }
}
