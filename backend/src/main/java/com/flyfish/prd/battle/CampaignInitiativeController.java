package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役级「结算行动顺序」端点（批次 66 / 契约 §1.1；业务规则 §18.1 #4 + §3.2 / §52.3）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/campaigns/{campaignId}/initiative` | **只有**本战役店家 / 管理员 |
 *
 * 为什么要有它：`T_CAMPAIGN_CHARACTER.turn_order` 原先只有「建战斗 → 结算先手」
 * （{@link BattleService#resolveInitiative}）一条写入路径，没打过仗的战役永远停在
 * 「先手未结算 → 谁都能动」的兜底态。本端点让主持人**不建战斗**也能把行动顺序排出来；
 * **不自动结算**（验收数据与真实战役默认仍是「行动顺序未排」，要点按钮）。
 *
 * 玩家在这里被 `40300` 挡掉；别店店家由服务层的 {@link BattleService#settleCampaignInitiative}
 * 判成 `40302`，战役不可见 / 不存在则是 `40411`——与其它战役写端点同一手法。
 *
 * **可以重复调用**（契约 §1.1）：每次重算并覆盖 `turn_order`，用于「中途加入新卡 /
 * 属性变了」之后重新排序（效力边界 ③：不做自动补排）。
 */
@RestController
@RequestMapping("/api")
public class CampaignInitiativeController {

    private final BattleService battleService;

    public CampaignInitiativeController(BattleService battleService) {
        this.battleService = battleService;
    }

    /**
     * 结算本战役的行动顺序（重算并覆盖 `turn_order = 1..N`，同一事务）。
     *
     * 无请求体：候选集与排序键都由服务端按契约 §1.2 决定，调用方没有可传的东西。
     */
    @PostMapping("/campaigns/{campaignId}/initiative")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.CampaignInitiativeView> settle(@PathVariable String campaignId) {
        return ApiResponse.ok(battleService.settleCampaignInitiative(campaignId, CurrentUser.id()));
    }
}
