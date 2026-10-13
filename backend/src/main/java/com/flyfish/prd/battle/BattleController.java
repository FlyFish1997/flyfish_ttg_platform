package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战斗接口（契约 §16.1 的 8 个端点，路径与字段名逐字照该节）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/campaigns/{campaignId}/battles` | 该战役的店家 / 管理员 |
 * | GET | `/api/campaigns/{campaignId}/battles` | 该战役的店家 / 管理员 / 参战玩家 |
 * | GET | `/api/battles/{battleId}` | 同上 |
 * | POST | `/api/battles/{battleId}/participants` | 该战役的店家 / 管理员 |
 * | POST | `/api/battles/{battleId}/initiative` | 同上 |
 * | POST | `/api/battles/{battleId}/actions` | 同上 |
 * | POST | `/api/battles/{battleId}/rounds/next` | 同上 |
 * | POST | `/api/battles/{battleId}/finish` | 同上 |
 *
 * 权限分两层（沿用 §14.1 的手法是「Controller 挡角色、Service 判归属」）：
 * - **写接口一律 {@code Roles.SHOP_OR_ADMIN}**——**玩家账号调 → `40300`**，在进服务层之前就被挡下；
 * - **读接口只要求登录**，"能看到哪一场"由 Service 按战役可见性判：不可见 → `40412`；
 *   是店家但不是这个战役的店家 → `40302`（§16.5 的逐端点表）。
 *
 * ⚠️ **本批刻意不加的端点**（都没有口径，接口留位）：参战者中途加入 / 退出（Q-72）、
 * 胜负判定（Q-71）、「由物品 / 技能恢复可战斗」（Q-73）、增益（Q-70）。
 */
@RestController
@RequestMapping("/api")
public class BattleController {

    private final BattleService battleService;

    public BattleController(BattleService battleService) {
        this.battleService = battleService;
    }

    /** 建一场战斗：`mapId` 必填且必须是该战役所用剧本下的地图；`randomSeed` 可选（测试注入）。 */
    @PostMapping("/campaigns/{campaignId}/battles")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleView> create(
            @PathVariable String campaignId,
            @Valid @RequestBody BattleDtos.CreateBattleRequest request) {
        return ApiResponse.ok(battleService.create(campaignId, CurrentUser.id(), request));
    }

    /** 该战役的战斗列表。 */
    @GetMapping("/campaigns/{campaignId}/battles")
    public ApiResponse<List<BattleDtos.BattleView>> list(@PathVariable String campaignId) {
        return ApiResponse.ok(battleService.listOfCampaign(campaignId, CurrentUser.id()));
    }

    /** 详情：战斗 + 参战者（含先手顺序）。 */
    @GetMapping("/battles/{battleId}")
    public ApiResponse<BattleDtos.BattleDetailView> detail(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.detail(battleId, CurrentUser.id()));
    }

    /** 加参战者：只能加本战役里「在用」的角色卡；重复加 → `40918`。 */
    @PostMapping("/battles/{battleId}/participants")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleParticipantView> addParticipant(
            @PathVariable String battleId,
            @Valid @RequestBody BattleDtos.AddParticipantRequest request) {
        return ApiResponse.ok(battleService.addParticipant(battleId, CurrentUser.id(), request));
    }

    /** 结算先手顺序：返回按 `initiativeOrder` 升序的参战者。**可重复调用**（重算并覆盖）。 */
    @PostMapping("/battles/{battleId}/initiative")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<BattleDtos.BattleParticipantView>> initiative(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.resolveInitiative(battleId, CurrentUser.id()));
    }

    /** 执行一次行动：移动 或 技能伤害。 */
    @PostMapping("/battles/{battleId}/actions")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleActionView> act(
            @PathVariable String battleId,
            @Valid @RequestBody BattleDtos.BattleActionRequest request) {
        return ApiResponse.ok(battleService.execute(battleId, CurrentUser.id(), request));
    }

    /** 进入下一回合：`roundNo + 1`，全体参战者体力点与职业点回满。 */
    @PostMapping("/battles/{battleId}/rounds/next")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleView> nextRound(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.nextRound(battleId, CurrentUser.id()));
    }

    /** 结束战斗（`status → FINISHED`、写 `endedAt`）——**不判胜负**。 */
    @PostMapping("/battles/{battleId}/finish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleView> finish(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.finish(battleId, CurrentUser.id()));
    }
}
