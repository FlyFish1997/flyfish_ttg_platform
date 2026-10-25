package com.flyfish.prd.campaign;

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
 * 战役角色卡接口（§18.1 的 5 个 + 批次 31 / §38.3 新增的 2 个，共 7 个）。
 *
 * **权限刻意不挂 {@code Roles.SHOP_OR_ADMIN}**：加卡与启停两个写口子对**店家与玩家都开放**
 * ——玩家放自己的玩家卡、店家放自己的 NPC 卡，判定在
 * {@link CampaignCharacterService}（§18.3 R3 / 校验 18）。
 * 挂上角色注解会把玩家的那条路直接堵死（40300），那正是本批要补上的那条路。
 *
 * 批次 31 的两个新端点（**恢复可战斗 / 经验补发**）是**店家 / 管理员专属**：
 * 方法上挂 {@code Roles.SHOP_OR_ADMIN}（玩家调 → `40300`），归属判定在服务层（不是这个战役的店家 → `40302`）。
 *
 * 三个读口子**只要求登录**：由 {@code SecurityConfig} 的
 * `anyRequest().authenticated()` 兜住（**不加 `permitAll`**），
 * "能看什么"由战役可见性决定（不可见 → **`40411`**，§18.3 R1）。
 *
 * ⚠️ `/characters/mine` 与 `/{campaignCharacterId}` **不在同一层**：本类没有
 * `GET /{campaignCharacterId}`（§18.1 只有两个 `POST`），所以不存在字面量与模板变量的先后问题；
 * 将来的读口子要加在这里的话，记住 Spring 是**字面量优先**——与
 * {@link CampaignController} 的注释同一条口径。
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}/characters")
public class CampaignCharacterController {

    private final CampaignCharacterService campaignCharacterService;

    public CampaignCharacterController(CampaignCharacterService campaignCharacterService) {
        this.campaignCharacterService = campaignCharacterService;
    }

    /** 把一张卡放进战役：body `{ characterId }`；**状态由服务端定**（R6，违反校验 19/14 只降级不报错）。 */
    @PostMapping
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> add(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignCharacterDtos.CreateCampaignCharacterRequest request) {
        return ApiResponse.ok(campaignCharacterService.add(campaignId, CurrentUser.id(), request));
    }

    /** 该战役的**全部**角色卡（含已停用）。店家或在团成员可见。 */
    @GetMapping
    public ApiResponse<List<CampaignCharacterDtos.CampaignCharacterView>> list(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignCharacterService.list(campaignId, CurrentUser.id()));
    }

    /** **我自己**放进这个战役的卡（店家 = 自己的 NPC 卡；玩家 = 自己的玩家卡）。 */
    @GetMapping("/mine")
    public ApiResponse<List<CampaignCharacterDtos.CampaignCharacterView>> mine(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignCharacterService.listMine(campaignId, CurrentUser.id()));
    }

    /** 停用自己放进去的卡（**幂等**）。 */
    @PostMapping("/{campaignCharacterId}/deactivate")
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> deactivate(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.deactivate(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /** 启用自己放进去的卡（**幂等**）；违反校验 19 / 14 → `40921` / `40919`。 */
    @PostMapping("/{campaignCharacterId}/activate")
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> activate(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.activate(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /**
     * **恢复可战斗**（批次 31，契约 §38.3）：店家 / 管理员专属；
     * 目标必须是本战役角色卡（`40414`）；置 `combat_status = FIGHTABLE`、生命值 `≤ 0` 时置 1；
     * 已可战斗 → 幂等 `200`；写 `BATTLE_COMBAT_RESTORE` 操作日志。
     */
    @PostMapping("/{campaignCharacterId}/restore-combat")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> restoreCombat(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.restoreCombat(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /**
     * **经验补发**（批次 31，契约 §38.3；批次 38 / §45.6 收紧）：店家 / 管理员专属；
     * body `{amount, reason?}`；`amount` **必须是 > 0 的整数**（`≤ 0` → `40000`）；
     * 经验累加后**自动两轨升级并重算上限**（§45.2），回执带升级结果；写 `CHAR_EXP_ADJUST` 日志。
     */
    @PostMapping("/{campaignCharacterId}/exp")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.ExpAdjustView> adjustExp(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @RequestBody CampaignCharacterDtos.ExpAdjustRequest request) {
        return ApiResponse.ok(campaignCharacterService.adjustExp(
                campaignId, campaignCharacterId, CurrentUser.id(), request));
    }
}
