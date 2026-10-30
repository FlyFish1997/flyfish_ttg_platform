package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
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
 * 战役层行动端点（批次 52 / D77，契约 §57.4，2 个端点）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/campaigns/{campaignId}/actions` | 卡主 / 本战役店家（自己名下 NPC 卡）/ 代打 |
 * | GET | `/api/campaigns/{campaignId}/actions` | 战役可见者 |
 *
 * **回合真源在战役层**（§57.3）：无论有没有进行中的战斗，动作都发到这里。
 * `POST` 不挂 `SHOP_OR_ADMIN`（玩家要能操作自己的卡），归属与回合判定在
 * {@link BattleService#executeCampaignAction}；`GET` 只要求登录，可见性同战役桌面。
 *
 * 战斗相关端点（建战斗 / 加参战者 / 结算先手 / 增益 / 结束战斗）仍在
 * {@link BattleController}，路径不变（§57.5）。
 */
@RestController
@RequestMapping("/api")
public class CampaignActionController {

    private final BattleService battleService;

    public CampaignActionController(BattleService battleService) {
        this.battleService = battleService;
    }

    /** 战役层行动流水：按 `created_at` 升序，`?roundNo=` 可选过滤。 */
    @GetMapping("/campaigns/{campaignId}/actions")
    public ApiResponse<List<BattleDtos.BattleActionView>> list(
            @PathVariable String campaignId,
            @RequestParam(required = false) Integer roundNo) {
        return ApiResponse.ok(battleService.listCampaignActions(campaignId, CurrentUser.id(), roundNo));
    }

    /**
     * 执行一次行动（六类：MOVE / SKILL_DAMAGE / WEAPON_DAMAGE / ITEM_USE / SKILL_CAST / SAY / END_TURN）。
     * 战斗内动作由服务端按「该战役进行中的战斗」判定，**不信任请求体的 `battleId`**。
     */
    @PostMapping("/campaigns/{campaignId}/actions")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<BattleDtos.BattleActionView> act(
            @PathVariable String campaignId,
            @Valid @RequestBody BattleDtos.BattleActionRequest request) {
        return ApiResponse.ok(battleService.executeCampaignAction(campaignId, CurrentUser.id(), request));
    }
}
