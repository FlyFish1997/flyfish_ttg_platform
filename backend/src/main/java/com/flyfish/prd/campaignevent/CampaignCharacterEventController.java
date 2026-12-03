package com.flyfish.prd.campaignevent;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 角色事件查看端点（D150 / 批次 146）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | {@code /api/campaigns/{campaignId}/events} | 战役可见者（{@code isAuthenticated()} + 服务层判定） |
 *
 * <p>权限口径与对话端点 / 行动流水端点逐字一致：玩家要能回看"我这一回合经历了什么"，
 * 所以只要求登录，<b>能看哪个战役</b>由战役可见性决定（{@code 40302} / {@code 40411}）。
 *
 * <p>三个查询参数都可选、可叠加：{@code roundNo} / {@code characterId}
 * （归属角色或对端角色任一匹配）/ {@code keyword}（影响说明、行动类型或角色名）。
 */
@RestController
@RequestMapping("/api")
public class CampaignCharacterEventController {

    private final CampaignCharacterEventService campaignCharacterEventService;

    public CampaignCharacterEventController(CampaignCharacterEventService campaignCharacterEventService) {
        this.campaignCharacterEventService = campaignCharacterEventService;
    }

    /**
     * 本战役的角色事件流水：按 {@code created_at} 升序，最多 1000 行。
     *
     * <p>{@code roundNo < 1} → {@code 40000}；{@code keyword} trim 后超 200 字 → {@code 40000}。
     */
    @GetMapping("/campaigns/{campaignId}/events")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<CampaignCharacterEventDtos.CampaignCharacterEventView>> list(
            @PathVariable String campaignId,
            @RequestParam(required = false) Integer roundNo,
            @RequestParam(required = false) String characterId,
            @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(campaignCharacterEventService.list(
                campaignId, CurrentUser.id(), roundNo, characterId, keyword));
    }
}
