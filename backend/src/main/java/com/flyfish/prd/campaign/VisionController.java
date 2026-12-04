package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 视野的 2 个端点（D167 / 契约 §140.4）。
 *
 * <p>权限刻意分开：
 * <ul>
 *   <li>{@code /vision/explore}：<b>战役可见者</b>（店家与在团玩家）都能调——玩家写入自己的探索记忆；
 *       店家调用返回 {@code newlyExplored = 0} 且不写库（主持人不受限）。</li>
 *   <li>{@code /characters/{id}/vision-share}：<b>店家 / 管理员专属</b>（玩家调 → {@code 40300}），
 *       归属判定在服务层（不是本战役店家 → {@code 40302}）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}")
public class VisionController {

    private final VisionService visionService;
    private final CampaignCharacterService campaignCharacterService;

    public VisionController(VisionService visionService, CampaignCharacterService campaignCharacterService) {
        this.visionService = visionService;
        this.campaignCharacterService = campaignCharacterService;
    }

    /** 写入探索记忆（幂等）。地图不属于本战役所挂剧本 → {@code 40000} / {@code 40407}；章节未推进到 → {@code 40952}。 */
    @PostMapping("/vision/explore")
    public ApiResponse<VisionDtos.ExploreView> explore(
            @PathVariable String campaignId,
            @RequestBody VisionDtos.ExploreRequest request) {
        String mapId = request == null ? null : request.mapId();
        return ApiResponse.ok(visionService.explore(campaignId, mapId, CurrentUser.id()));
    }

    /**
     * 店家开 / 关某个 NPC 的视野共享。
     * 玩家卡 → {@code 40000}；不是本战役店家 → {@code 40302}；目标不是本战役角色卡 → {@code 40414}；
     * 终态战役 → {@code 40902}。回执是既有形状的 {@code CampaignCharacterView}。
     */
    @PostMapping("/characters/{campaignCharacterId}/vision-share")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> shareVision(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @RequestBody VisionDtos.ShareRequest request) {
        Object raw = request == null ? null : request.shared();
        if (!(raw instanceof Boolean shared)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "shared 必须是布尔值");
        }
        visionService.shareVision(campaignId, campaignCharacterId, CurrentUser.id(), shared);
        return ApiResponse.ok(campaignCharacterService.viewOf(campaignId, campaignCharacterId, CurrentUser.id()));
    }
}
