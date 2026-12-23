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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战役层行动端点（D77，契约 §57.4；契约 §64 追加换章，§64.3，共 3 个端点）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/campaigns/{campaignId}/actions` | 卡主 / 本战役店家（自己名下 NPC 卡）/ 代打 |
 * | GET | `/api/campaigns/{campaignId}/actions` | 战役可见者 |
 * | POST | `/api/campaigns/{campaignId}/actions/transfer-chapter` | **只有**本战役店家 / 管理员（契约 §64 换章） |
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
    private final com.flyfish.prd.item.CharacterItemService characterItemService;

    public CampaignActionController(BattleService battleService,
                                    com.flyfish.prd.item.CharacterItemService characterItemService) {
        this.battleService = battleService;
        this.characterItemService = characterItemService;
    }

    /**
     * 战役层行动流水：按 `created_at` 升序，`?roundNo=` 可选过滤。
     *
     * <p>（批次 146 / D150）加可选 `?keyword=`：模糊匹配 {@code say_text}、{@code action_type}
     * 与行动者 / 目标<b>角色名</b>，与 {@code roundNo} 叠加（AND）。规则与对话 / 角色事件两个
     * 端点共用 {@code SearchKeywords}：{@code null} / 空 = 不过滤，trim 后超 200 字 → {@code 40000}。
     */
    @GetMapping("/campaigns/{campaignId}/actions")
    public ApiResponse<List<BattleDtos.BattleActionView>> list(
            @PathVariable String campaignId,
            @RequestParam(required = false) Integer roundNo,
            @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(battleService.listCampaignActions(
                campaignId, CurrentUser.id(), roundNo, keyword));
    }

    /**
     * 执行一次行动（六类：MOVE / SKILL_DAMAGE / WEAPON_DAMAGE / ITEM_USE / SKILL_CAST / SAY / END_TURN）。
     * 战斗功能已整体删除（D168）：动作只落在战役层，不存在战斗上下文或 `battleId`。
     */
    @PostMapping("/campaigns/{campaignId}/actions")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<BattleDtos.BattleActionView> act(
            @PathVariable String campaignId,
            /** 发起标签页的随机 id（可选）：实时事件原样带回，发起标签页据此忽略自己的回显。 */
            @RequestParam(required = false) String clientId,
            @Valid @RequestBody BattleDtos.BattleActionRequest request) {
        return ApiResponse.ok(battleService.executeCampaignAction(campaignId, CurrentUser.id(), request, clientId));
    }

    /**
     * **跨章节换位**（契约 §64.3）：主持人把一张卡从当前章节地图搬到目标章节地图。
     *
     * 只有本战役店家 / 管理员能调（玩家在这里被挡成 `40300`；别店店家在服务层给 `40302`）。
     * 它**不是** `POST /actions` 的一种 `actionType`：换位会强制写一条 `END_TURN`（该角色回合结束），
     * 语义与"执行一个动作"不同，所以单独成端点（契约 §64.3 的 6 步执行顺序都在服务层同一事务里）。
     */
    @PostMapping("/campaigns/{campaignId}/actions/transfer-chapter")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.TransferChapterView> transferChapter(
            @PathVariable String campaignId,
            @Valid @RequestBody BattleDtos.TransferChapterRequest request) {
        return ApiResponse.ok(battleService.transferChapter(campaignId, CurrentUser.id(), request));
    }

    /**
     * **新角色落位**（批次 153 / 契约 §144.2）：主持人把刚加入战役、还没有地图位置的角色
     * （玩家角色 / NPC / 固定物建筑）第一次放上某一章的某一格。
     *
     * <p>与「换章落位」分开的两个理由：额度不同（只收第一次落位）、副作用不同
     * （不结束任何人的回合；参与排序从**下一个回合**开始）。玩家调 → `40300`；
     * 别店店家在服务层 → `40302`。
     */
    @PostMapping("/campaigns/{campaignId}/actions/place-character")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BattleDtos.PlaceCampaignCharacterView> placeCharacter(
            @PathVariable String campaignId,
            @Valid @RequestBody BattleDtos.PlaceCampaignCharacterRequest request) {
        return ApiResponse.ok(battleService.placeCampaignCharacter(campaignId, CurrentUser.id(), request));
    }

    /**
     * **主持人发放物品**（D183 / 契约 §158.2）：本战役店家 / 管理员把一件启用物品直接发到
     * 本战役某张在用角色卡的背包（散放）。玩家调 → `40300`；别店店家 → `40302`；
     * 容量不足 `40014`、未装备背包 `40013`、物品停用 `40000`。不写行动流水。
     */
    @PostMapping("/campaigns/{campaignId}/actions/grant-item")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<com.flyfish.prd.item.ItemDtos.CharacterItemsView> grantItem(
            @PathVariable String campaignId,
            @Valid @RequestBody BattleDtos.GrantItemRequest request) {
        return ApiResponse.ok(characterItemService.grantToCampaignCharacter(
                campaignId, request.campaignCharacterId(), request.itemId(), request.quantity(), CurrentUser.id()));
    }
}
