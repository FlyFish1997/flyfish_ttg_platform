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
 * 战斗接口（契约 §16.1 的 8 个端点 + 批次 31 / §38.3 新增的 4 个，共 12 个；路径与字段名逐字照契约）。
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
 * | POST | `/api/battles/{battleId}/finish` | 同上（批次 31 起可带 `{result?}`） |
 * | GET | `/api/battles/{battleId}/buffs` | **战斗可见者**（只要求登录，按战斗可见性判） |
 * | POST | `/api/battles/{battleId}/buffs` | 该战役的店家 / 管理员 |
 * | POST | `/api/battles/{battleId}/participants/{participantId}/leave` | 该战役的店家 / 管理员 |
 *
 * 另两个批次 31 端点挂在战役角色卡路径下（`restore-combat` / `exp`），见
 * {@code campaign.CampaignCharacterController}。
 *
 * 权限分两层（沿用 §14.1 的手法是「Controller 挡角色、Service 判归属」）：
 * - **写接口一律 {@code Roles.SHOP_OR_ADMIN}**——**玩家账号调 → `40300`**，在进服务层之前就被挡下；
 * - **读接口只要求登录**，"能看到哪一场"由 Service 按战役可见性判：不可见 → `40412`；
 *   是店家但不是这个战役的店家 → `40302`（§16.5 / §38.3 的逐端点表）。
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

    /**
     * 加参战者：只能加本战役里「在用」的角色卡；重复加 → `40918`。
     * 批次 31 起按「无行动且第 1 回合 → 加入回合 0，否则当前回合」记录 `join_round`。
     */
    @PostMapping("/battles/{battleId}/participants")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleParticipantView> addParticipant(
            @PathVariable String battleId,
            @Valid @RequestBody BattleDtos.AddParticipantRequest request) {
        return ApiResponse.ok(battleService.addParticipant(battleId, CurrentUser.id(), request));
    }

    /** 中途退出：`participant_status = LEFT`、`left_round = 当前回合`；已退出 → `40935`。 */
    @PostMapping("/battles/{battleId}/participants/{participantId}/leave")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleParticipantView> leave(
            @PathVariable String battleId,
            @PathVariable String participantId) {
        return ApiResponse.ok(battleService.leave(battleId, participantId, CurrentUser.id()));
    }

    /** 结算先手顺序（批次 31 起按**有效属性**比较）：返回按 `initiativeOrder` 升序的参战者。**可重复调用**。 */
    @PostMapping("/battles/{battleId}/initiative")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<BattleDtos.BattleParticipantView>> initiative(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.resolveInitiative(battleId, CurrentUser.id()));
    }

    /** 执行一次行动：移动 或 技能伤害（批次 31 起：在战 / 回合门槛校验 + 胜负自动判定）。 */
    @PostMapping("/battles/{battleId}/actions")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleActionView> act(
            @PathVariable String battleId,
            @Valid @RequestBody BattleDtos.BattleActionRequest request) {
        return ApiResponse.ok(battleService.execute(battleId, CurrentUser.id(), request));
    }

    /** 进入下一回合：`roundNo + 1`，全体参战者体力点与职业点回满，本场增益剩余回合 −1（下限 0）。 */
    @PostMapping("/battles/{battleId}/rounds/next")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleView> nextRound(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.nextRound(battleId, CurrentUser.id()));
    }

    /**
     * 结束战斗：body **可选** `{result?}`（缺省 / 空 → `ABORTED`），四值以外 → `40000`；
     * 写 `status = FINISHED` / `ended_at` / `result`，并按 §38.7 结算经验。已结束 → `40917`。
     */
    @PostMapping("/battles/{battleId}/finish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleFinishView> finish(
            @PathVariable String battleId,
            @RequestBody(required = false) BattleDtos.FinishBattleRequest request) {
        return ApiResponse.ok(battleService.finish(
                battleId, CurrentUser.id(), request == null ? null : request.result()));
    }

    /** 增益列表：战斗可见者可读（不可见 → `40412`），按 `createdAt` 升序。 */
    @GetMapping("/battles/{battleId}/buffs")
    public ApiResponse<List<BattleDtos.BattleBuffView>> listBuffs(@PathVariable String battleId) {
        return ApiResponse.ok(battleService.listBuffs(battleId, CurrentUser.id()));
    }

    /**
     * 施加一条增益（店家 / 管理员）：
     * `{targetCampaignCharacterId, attrCode, modifierValue, sourceType, sourceId, remainingRounds, firstStrike?}`
     * （`firstStrike` 批次 47 / §52.5 起可选、缺省 0、只收 0/1）。
     */
    @PostMapping("/battles/{battleId}/buffs")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.BattleBuffView> applyBuff(
            @PathVariable String battleId,
            @RequestBody BattleDtos.ApplyBuffRequest request) {
        return ApiResponse.ok(battleService.applyBuff(battleId, CurrentUser.id(), request));
    }
}
