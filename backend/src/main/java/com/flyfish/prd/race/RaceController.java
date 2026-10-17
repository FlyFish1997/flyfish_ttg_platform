package com.flyfish.prd.race;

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
 * 种族定义接口（契约 §27.2，批次 20）。6 个端点：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/races` | 登录（默认只出启用项；管理员可看停用项） |
 * | GET | `/api/races/{raceId}` | 登录（**任意状态**都读得到） |
 * | POST | `/api/races` | **管理员** |
 * | PUT | `/api/races/{raceId}` | **管理员** |
 * | POST | `/api/races/{raceId}/enable` `/disable` | **管理员** |
 *
 * 读侧只要登录：建卡表单要拿种族下拉、卡详情要显示种族名，而 `GET` 不含写能力。
 * 详情**不按状态过滤**（停用种族可能已被旧卡引用，前端要能显示它是谁）。
 *
 * 管理员判定用 {@code hasRole('ADMIN')} 的既有写法（与 {@code ItemController} 一致）：
 * {@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，直接写进注解不是 SpEL，会启动即报错。
 *
 * 种族值（`T_RACE_ATTR`）不在这里：它有自己的 `GET/PUT /api/race-attrs`（§25.5）。
 */
@RestController
@RequestMapping("/api/races")
public class RaceController {

    private final RaceService raceService;

    public RaceController(RaceService raceService) {
        this.raceService = raceService;
    }

    /**
     * 列表。`status` 可省（缺省看启用项）；`DISABLED` 是管理员专属
     * （非管理员传它 → `40300`，§27.1）。
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<RaceDtos.RaceView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(raceService.list(status, Roles.ADMIN.equals(CurrentUser.type())));
    }

    /** 详情：任意状态；不存在 → `40417`。 */
    @GetMapping("/{raceId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<RaceDtos.RaceView> get(@PathVariable String raceId) {
        return ApiResponse.ok(raceService.detail(raceId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<RaceDtos.RaceView> create(
            @RequestBody RaceDtos.SaveRaceRequest request) {
        return ApiResponse.ok(raceService.create(request));
    }

    @PutMapping("/{raceId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<RaceDtos.RaceView> update(
            @PathVariable String raceId,
            @RequestBody RaceDtos.SaveRaceRequest request) {
        return ApiResponse.ok(raceService.update(raceId, request));
    }

    @PostMapping("/{raceId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<RaceDtos.RaceView> enable(@PathVariable String raceId) {
        return ApiResponse.ok(raceService.enable(raceId));
    }

    @PostMapping("/{raceId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<RaceDtos.RaceView> disable(@PathVariable String raceId) {
        return ApiResponse.ok(raceService.disable(raceId));
    }
}
