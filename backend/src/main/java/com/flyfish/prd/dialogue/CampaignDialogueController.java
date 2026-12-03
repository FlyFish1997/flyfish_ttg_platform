package com.flyfish.prd.dialogue;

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
 * 对话查看端点（D150 / 批次 146）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | {@code /api/campaigns/{campaignId}/dialogues} | 战役可见者（{@code isAuthenticated()} + 服务层判定） |
 *
 * <p><b>为什么只挂 {@code isAuthenticated()} 而不挂 {@code SHOP_OR_ADMIN}</b>：战役桌面是玩家也在用的
 * 界面，玩家要能回看"这场里谁说了什么"。能看到<b>哪个战役</b>的对话由战役可见性决定
 * （不可见 → {@code 40411}、别的店家 → {@code 40302}），与行动流水端点
 * （{@code CampaignActionController#list}）**同一份**判定，不在这里另写。
 *
 * <p>三个查询参数都可选、可叠加：{@code roundNo}（回合）/{@code characterId}
 * （说话者或听者任一匹配）/{@code keyword}（内容或角色名模糊匹配）。
 */
@RestController
@RequestMapping("/api")
public class CampaignDialogueController {

    private final CampaignDialogueService campaignDialogueService;

    public CampaignDialogueController(CampaignDialogueService campaignDialogueService) {
        this.campaignDialogueService = campaignDialogueService;
    }

    /**
     * 本战役的对话流水：按 {@code created_at} 升序，最多 1000 行。
     *
     * <p>{@code roundNo < 1} → {@code 40000}；{@code keyword} trim 后超 200 字 → {@code 40000}
     * （两个校验都在服务层，因为越界要的是 {@code 40000} 而不是 {@code @Valid} 的统一翻译）。
     */
    @GetMapping("/campaigns/{campaignId}/dialogues")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<CampaignDialogueDtos.CampaignDialogueView>> list(
            @PathVariable String campaignId,
            @RequestParam(required = false) Integer roundNo,
            @RequestParam(required = false) String characterId,
            @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(campaignDialogueService.list(
                campaignId, CurrentUser.id(), roundNo, characterId, keyword));
    }
}
