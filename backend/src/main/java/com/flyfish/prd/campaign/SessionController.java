package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 场次与出勤接口（§14.3 / §14.6）。
 *
 * **场次没有"进行中"状态**（§14.6）：`SESSION_STATUS` 只有 `计划中 / 已结束 / 已取消`，
 * 开始一场之后状态**仍是 `计划中`**，靠 `actualStartAt != null && actualEndAt == null`
 * 表达"进行中"——界面自己加标签，不往字典塞新码值。
 *
 * 出勤两个口子分工明确：
 * - `GET /{sessionId}/attendance`（**店家侧**）：在团成员名单，没记的人 `status = null`；
 * - `GET /{sessionId}/attendance/me`（**玩家侧**）：我在这一场的状态。
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final CampaignService campaignService;

    public SessionController(CampaignService campaignService) {
        this.campaignService = campaignService;
    }

    /**
     * 某一场的出勤名单：该战役**在团成员**，**这一场还没记的人 `status = null`**。
     * 店家侧（挂 `SHOP_OR_ADMIN`）——玩家看自己的走 `/attendance/me`。
     */
    @GetMapping("/{sessionId}/attendance")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignDtos.AttendanceView>> attendance(@PathVariable String sessionId) {
        return ApiResponse.ok(campaignService.listAttendance(sessionId, CurrentUser.id()));
    }

    /**
     * 批量记出勤：`{ "records": [ { "userId": "...", "status": "PRESENT" } ] }`，
     * 返回**保存后的全量**名单（与 GET 同一形状，§14.6）。
     */
    @PutMapping("/{sessionId}/attendance")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignDtos.AttendanceView>> recordAttendance(
            @PathVariable String sessionId,
            @Valid @RequestBody CampaignDtos.AttendanceRequest request) {
        return ApiResponse.ok(campaignService.recordAttendance(
                sessionId, CurrentUser.id(), request.records()));
    }

    /** 玩家侧：我在这一场里的出勤（没记过 → `status = null` 的 200，前端显示"未记录"）。 */
    @GetMapping("/{sessionId}/attendance/me")
    public ApiResponse<CampaignDtos.MyAttendanceView> myAttendance(@PathVariable String sessionId) {
        return ApiResponse.ok(campaignService.myAttendance(sessionId, CurrentUser.id()));
    }

    /** 改场次：计划起止时间 / 纪要。 */
    @PutMapping("/{sessionId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.SessionView> updateSession(
            @PathVariable String sessionId,
            @Valid @RequestBody CampaignDtos.UpdateSessionRequest request) {
        return ApiResponse.ok(campaignService.updateSession(sessionId, CurrentUser.id(), request));
    }

    /** 开始本场：写 `actual_start_at`（状态仍是 `计划中`）。 */
    @PostMapping("/{sessionId}/start")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.SessionView> start(@PathVariable String sessionId) {
        return ApiResponse.ok(campaignService.startSession(sessionId, CurrentUser.id()));
    }

    /** 结束本场：`actual_end_at` + 进度章节（必须属于该战役的剧本）+ 纪要。 */
    @PostMapping("/{sessionId}/finish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.SessionView> finish(
            @PathVariable String sessionId,
            @Valid @RequestBody(required = false) CampaignDtos.FinishSessionRequest request) {
        CampaignDtos.FinishSessionRequest body = request == null
                ? new CampaignDtos.FinishSessionRequest(null, null)
                : request;
        return ApiResponse.ok(campaignService.finishSession(sessionId, CurrentUser.id(), body));
    }

    /** 取消本场。 */
    @PostMapping("/{sessionId}/cancel")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.SessionView> cancel(@PathVariable String sessionId) {
        return ApiResponse.ok(campaignService.cancelSession(sessionId, CurrentUser.id()));
    }
}
