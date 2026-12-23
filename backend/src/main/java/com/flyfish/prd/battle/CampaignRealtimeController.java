package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役桌面实时动作事件轮询端点（2026-12-23 用户需求）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | {@code /api/campaigns/{campaignId}/realtime?afterSeq=} | 战役可见者（店家 / 在团成员） |
 *
 * <p>首次不带 {@code afterSeq} 只取基线序号；之后带上次的 {@code latestSeq} 持续轮询。
 * 用短轮询而不是双向长连接：动作事件只在动作提交后产生一次，前端以几百毫秒间隔读取即可满足
 * 「所有参与者一起看到动画」，且不需要引入新的 WebSocket 依赖或改变无状态鉴权方式。
 */
@RestController
@RequestMapping("/api/campaigns")
public class CampaignRealtimeController {

    private final CampaignRealtimeService realtimeService;

    public CampaignRealtimeController(CampaignRealtimeService realtimeService) {
        this.realtimeService = realtimeService;
    }

    @GetMapping("/{campaignId}/realtime")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<CampaignRealtimeDtos.RealtimePollView> poll(
            @PathVariable String campaignId,
            @RequestParam(required = false) Long afterSeq) {
        return ApiResponse.ok(realtimeService.poll(campaignId, CurrentUser.id(), afterSeq));
    }
}
