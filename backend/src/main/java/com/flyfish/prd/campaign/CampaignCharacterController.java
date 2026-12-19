package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战役角色卡接口（§18.1 的 5 个 + §38.3 新增的 2 个 + 批次 84 的 2 个，共 9 个）。
 *
 * 加卡（拉卡）**只允许店家 / 管理员**（用户 2026-12-19：玩家不可自助放卡进战役，只允许店家拉卡）：
 * 控制器方法挂 {@code Roles.SHOP_OR_ADMIN}，玩家调用 → {@code 40300}；
 * 具体归属与卡类别判定在 {@link CampaignCharacterService}。
 * 启停仍不挂角色注解：店家启停自己的 NPC 卡、玩家启停自己名下已在战役里的玩家卡。
 *
 * 契约 §38 的两个新端点（**恢复可战斗 / 经验补发**）是**店家 / 管理员专属**：
 * 方法上挂 {@code Roles.SHOP_OR_ADMIN}（玩家调 → `40300`），归属判定在服务层（不是这个战役的店家 → `40302`）。
 *
 * 批次 84 的**手动升级 / 属性点加点**两个端点同样**不挂**角色注解（契约 §81.3）：
 * 店家可操作本战役全部角色、玩家只能操作自己的卡，判定在 {@link CharacterGrowthService}。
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
    /** 批次 84（契约 §81.3）：手动升级 / 属性点加点的权限 + 分流 + 日志实现。 */
    private final CharacterGrowthService characterGrowthService;
    /** （D162，契约 §132）：战役内放入 / 移除固定物建筑的两个店家口子。 */
    private final FixedBuildingService fixedBuildingService;

    public CampaignCharacterController(CampaignCharacterService campaignCharacterService,
                                       CharacterGrowthService characterGrowthService,
                                       FixedBuildingService fixedBuildingService) {
        this.campaignCharacterService = campaignCharacterService;
        this.characterGrowthService = characterGrowthService;
        this.fixedBuildingService = fixedBuildingService;
    }

    /** 把一张卡放进战役：body `{ characterId }`；**状态由服务端定**（R6，违反校验 19/14 只降级不报错）。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> add(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignCharacterDtos.CreateCampaignCharacterRequest request) {
        return ApiResponse.ok(campaignCharacterService.add(campaignId, CurrentUser.id(), request));
    }

    /**
     * **拉人时可选的玩家角色卡**（批次 157 / 契约 §147）：`GET .../characters/player-cards?userId=`。
     *
     * <p>店家 / 管理员专属；只返回该玩家**已启用、且还没有**在本战役里的 `PLAYER` 卡，
     * 并标出「在别的未结束战役里已在用」（拉进来会先停用）。
     */
    @GetMapping("/player-cards")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignCharacterDtos.PlayerCardCandidateView>> playerCards(
            @PathVariable String campaignId,
            @RequestParam String userId) {
        return ApiResponse.ok(campaignCharacterService.playerCardCandidates(
                campaignId, CurrentUser.id(), userId));
    }

    /** 该战役的**全部**角色卡（含已停用）。店家或在团成员可见。 */
    @GetMapping
    public ApiResponse<List<CampaignCharacterDtos.CampaignCharacterView>> list(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignCharacterService.list(campaignId, CurrentUser.id()));
    }

    /** **我自己**名下的、已在本战役里的卡（店家 = 自己的 NPC 卡；玩家 = 自己的玩家卡，含店家拉入的）。 */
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
     * **恢复可战斗**（契约 §38.3）：店家 / 管理员专属；
     * 目标必须是本战役角色卡（`40414`）；置 `combat_status = FIGHTABLE`、生命值 `≤ 0` 时置 1；
     * 已可战斗 → 幂等 `200`；写 `BATTLE_COMBAT_RESTORE` 操作日志。
     */
    /**
     * **放置固定物建筑**（D164，契约 §134）：店家 / 管理员专属，只能操作自己的战役。
     *
     * <p>把**已经引入本战役**的那张固定物建筑放到某张图的某一格。目标图必须属于本战役所挂剧本
     * （否则 {@code 40407}）；通行属性 / 体力 / 占格仍由位置模块判（固定物建筑跳过前两条）。
     * 不是固定物建筑 → {@code 40000}；不是本战役店家 → {@code 40302}；终态战役 → {@code 40902}。
     */
    @PostMapping("/{campaignCharacterId}/fixed-building-place")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<com.flyfish.prd.position.PositionDtos.PositionView> placeFixedBuilding(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @Valid @RequestBody FixedBuildingDtos.PlaceFixedBuildingRequest request) {
        return ApiResponse.ok(fixedBuildingService.placeOnMap(
                campaignId, campaignCharacterId, CurrentUser.id(),
                request.mapId(), request.rowNo(), request.colNo()));
    }

    /**
     * **调整固定物建筑的生命值**（D164 追加 / 契约 §136）：店家 / 管理员专属。
     *
     * <p>只改**生效生命值**（副本）；归 0 → 本战役行置「不可战斗」，> 0 → 「可战斗」。
     * 非固定物建筑 → {@code 40000}；不是本战役店家 → {@code 40302}；终态战役 → {@code 40902}；
     * 超过上限 → {@code 40000}。
     */
    @PostMapping("/{campaignCharacterId}/fixed-building-health")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<FixedBuildingDtos.FixedBuildingHealthView> adjustFixedBuildingHealth(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @Valid @RequestBody FixedBuildingDtos.AdjustFixedBuildingHealthRequest request) {
        return ApiResponse.ok(fixedBuildingService.adjustHealth(
                campaignId, campaignCharacterId, CurrentUser.id(), request.healthPoint()));
    }

    /**
     * **移除固定物建筑**（D162，契约 §132）：把它在本战役里置停用（行保留，不物理删除）。
     *
     * <p>不是固定物建筑 → {@code 40000}（普通 NPC / 玩家卡走既有停用入口）；
     * 不是本战役店家 → {@code 40302}；终态战役 → {@code 40902}。
     */
    @PostMapping("/{campaignCharacterId}/fixed-building-remove")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> removeFixedBuilding(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(fixedBuildingService.remove(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    @PostMapping("/{campaignCharacterId}/restore-combat")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> restoreCombat(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.restoreCombat(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /**
     * **主持人指定 / 取消指定 NPC 参与行动排序**（用户 2026-12-19）。
     *
     * <p>店家 / 管理员专属（玩家 → 40300）；只能指定本战役里的普通 NPC；
     * 终态战役 → 40902。回执是该战役角色卡视图（含 `turnDesignated`）。
     */
    @PostMapping("/{campaignCharacterId}/turn-designation")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> setTurnDesignation(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @RequestBody(required = false) CampaignCharacterDtos.TurnDesignationRequest request) {
        Object raw = request == null ? null : request.designated();
        if (!(raw instanceof Boolean designated)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "designated 必须是布尔值");
        }
        return ApiResponse.ok(campaignCharacterService.setTurnDesignation(
                campaignId, campaignCharacterId, CurrentUser.id(), designated));
    }

    /**
     * **经验补发**（契约 §38.3；§45.6 收紧）：店家 / 管理员专属；
     * body `{amount,reason?}`；`amount` **必须是 > 0 的整数**（`≤ 0` → `40000`）；
     * 经验累加（**批次 84 起不再自动升级**，升级走下面的手动端点）；写 `CHAR_EXP_ADJUST` 日志。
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

    /**
     * **手动升级**（批次 84，契约 §81.3 / 业务规则 §37 R1）：空 body。
     *
     * **权限刻意不挂 {@code Roles.SHOP_OR_ADMIN}**：店家可操作本战役全部角色、玩家可操作自己的卡，
     * 判定在 {@code CharacterGrowthService}（挂角色注解会把玩家的那条路直接堵死）。
     * 两轨都不可升 → `40958`；写 `CHAR_LEVEL_UP` 日志。
     */
    @PostMapping("/{campaignCharacterId}/level-up")
    public ApiResponse<CampaignCharacterDtos.CharacterGrowthView> levelUp(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(characterGrowthService.levelUp(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /**
     * **属性点加点**（批次 84，契约 §81.3 / 业务规则 §37 R2）：body 五项增量
     * （每项可空、给了 ≥ 1 的整数、至少一项）。权限同 {@link #levelUp}。
     * 点数不足 → `40959`；加后超上限 / 增量非法 / 数值未初始化 → `40000`；写 `CHAR_ATTR_ALLOCATE` 日志。
     */
    @PostMapping("/{campaignCharacterId}/attributes")
    public ApiResponse<CampaignCharacterDtos.CharacterGrowthView> allocateAttributes(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId,
            @RequestBody(required = false) CampaignCharacterDtos.AttributeAllocationRequest request) {
        return ApiResponse.ok(characterGrowthService.allocateAttributes(
                campaignId, campaignCharacterId, CurrentUser.id(), request));
    }
}
