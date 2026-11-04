package com.flyfish.prd.campaignbuff;

import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战役增减益接口（批次 71，契约 §70.7）。三个端点，接口数 248 → 251：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/campaigns/{campaignId}/buffs` | 战役可见者（`isAuthenticated()` + 服务层判定） |
 * | POST | `/api/campaigns/{campaignId}/buffs` | `SHOP_OR_ADMIN`（且必须是该战役店家） |
 * | POST | `/api/campaigns/{campaignId}/buffs/{campaignBuffId}/remove` | 同上 |
 *
 * **为什么 GET 不挂 `SHOP_OR_ADMIN`**：战役桌面是玩家也在用的界面，玩家要看得见
 * 「我身上还有哪些增减益、还剩几回合」（契约 §70.10 的战役桌面面板）。
 * 能看到什么由战役可见性决定（`CampaignService#requireVisibleCampaign`，不可见 → `40411`），
 * 与 §14.1 / §18.3 R1 同一判法——**本类不另写一份可见性判定**。
 *
 * **为什么移除是 POST 而不是 DELETE**：全库既有写端点一律 POST + `/remove` 子路径
 * （`/members/{id}/remove`、`/finish`、`/cancel`），DELETE 在本项目没有先例。
 *
 * 路径与 {@code CampaignController} 同级但**不在那个类里**：那个类已经承载战役 / 成员 / 场次 / 出勤
 * 四件事，而本模块有两处独立规则（即时结算 + 到期物理删除）与三个依赖模块
 * （增减益定义 / 地图 / 角色卡）。与 {@code scenario.forbidden} 独立成包同一个理由。
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}/buffs")
public class CampaignBuffController {

    private final CampaignBuffService campaignBuffService;
    private final CampaignService campaignService;

    public CampaignBuffController(CampaignBuffService campaignBuffService, CampaignService campaignService) {
        this.campaignBuffService = campaignBuffService;
        this.campaignService = campaignService;
    }

    /**
     * 本战役全部实例行（`?targetType=MAP_CELL` / `CHARACTER` 过滤）。
     *
     * 可见性先判（不可见 → `40411`）再读；`targetType` 给了就必须是字典
     * {@code CAMPAIGN_BUFF_TARGET} 的两项之一，否则按"这一类没有行"返回空数组——
     * 这里**不判 40000**：它只是一个过滤条件，给错了返回空比报错更不容易把桌面打崩
     * （写入口才需要严格校验码值）。
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<CampaignBuffDtos.CampaignBuffView>> list(
            @PathVariable String campaignId,
            @RequestParam(required = false) String targetType) {
        // 40411：不可见即 404（§14.1 判法）。判定复用战役模块的唯一实现，不在这里另写。
        campaignService.requireVisibleCampaign(campaignId, CurrentUser.id());
        return ApiResponse.ok(campaignBuffService.list(campaignId, targetType));
    }

    /** 施加到角色：`{campaignCharacterId, buffId, durationRounds?}`，施加即结算（契约 §70.7）。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignBuffDtos.CampaignBuffView> apply(
            @PathVariable String campaignId,
            @RequestBody(required = false) CampaignBuffDtos.ApplyBuffRequest request) {
        return ApiResponse.ok(campaignBuffService.apply(campaignId, CurrentUser.id(), request));
    }

    /**
     * 移除一条实例行（**物理删除**）。
     *
     * 「不存在」幂等成功、「不属于本战役」`40433` ——两者的区分写在
     * {@link CampaignBuffService#remove} 的注释里（Lead 2026-11-04 裁定）。
     */
    @PostMapping("/{campaignBuffId}/remove")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<Void> remove(@PathVariable String campaignId,
                                    @PathVariable String campaignBuffId) {
        campaignBuffService.remove(campaignId, CurrentUser.id(), campaignBuffId);
        return ApiResponse.ok();
    }
}
