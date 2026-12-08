package com.flyfish.prd.campaign;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager;
import com.flyfish.prd.position.PositionService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 战役内「引入 / 移除 / 放置固定物建筑」（D164，契约 §134）。
 *
 * <p>用户口径（2026-12-02 拍板）：「任意引入」= 从**已建的固定物建筑卡池**里任选一张拉进战役；
 * 战役中店家要有**放置**它的功能；原本「随手新建并放入」的功能**删掉**。
 *
 * <p>所以这里只剩两个战役级写口：
 * <ul>
 *   <li><b>引入</b>：直接复用既有的 {@link CampaignCharacterService#add}（传卡池里的
 *       {@code characterId}）——拉卡、镜像、行动点初始化、禁用清单全走同一份实现；</li>
 *   <li><b>移除</b>：把该行置停用（不删行）。</li>
 *   <li><b>放置</b>：把已引入的那张卡放到本战役某张图的某一格（复用
 *       {@link PositionService#place}，通行属性 / 体力对固定物建筑本来就是跳过的）。</li>
 * </ul>
 *
 * <p>判序与其它战役写口同形：战役不存在 / 不可见 → 40411；不是本战役店家 → 40302；
 * 终态战役 → 40902。
 */
@Service
public class FixedBuildingService {

    private final CampaignService campaignService;
    private final CampaignCharacterService campaignCharacterService;
    private final CharacterService characterService;
    private final PositionService positionService;
    private final CampaignSnapshotManager campaignSnapshotManager;
    private final JdbcTemplate jdbc;
    /**
     * （批次 159 / 契约 §149.3）战役镜像只读口：放固定物建筑前的「图属于本战役」判定
     * 只读 {@code T_CAMPAIGN_MAP_SNAPSHOT}，不回查 {@code T_MAP} / {@code T_CHAPTER}。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror;

    public FixedBuildingService(CampaignService campaignService,
                                CampaignCharacterService campaignCharacterService,
                                CharacterService characterService,
                                PositionService positionService,
                                CampaignSnapshotManager campaignSnapshotManager,
                                JdbcTemplate jdbc,
                                com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror) {
        this.campaignService = campaignService;
        this.campaignCharacterService = campaignCharacterService;
        this.characterService = characterService;
        this.positionService = positionService;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.jdbc = jdbc;
        this.mirror = mirror;
    }

    /**
     * 从本战役移除一个固定物建筑（店家 / 管理员）：置停用，行保留。
     *
     * <p>非固定物建筑走这个端点 → 40000：这个口子只服务固定物建筑，别拿它当通用「移除角色卡」用
     * （普通 NPC / 玩家卡仍走既有的停用端点，判权口径不同）。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView remove(
            String campaignId, String campaignCharacterId, String operatorId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);  // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能从自己开的战役里移除固定物建筑");      // 40302
        }
        CampaignCharacterEntity row = campaignCharacterService.requireRowOfCampaign(
                campaignId, campaignCharacterId);                                                  // 40414
        CharacterEntity card = characterService.requireOwnedByAnyKind(
                row.getCharacterId(), operatorId);                                                 // 40302 / 40406
        if (!CharacterKinds.FIXED_BUILDING.equals(card.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "这张卡不是固定物建筑：普通 NPC / 玩家卡请用「停用」入口移除");               // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能移除固定物建筑");            // 40902
        }
        CampaignCharacterDtos.CampaignCharacterView view =
                campaignCharacterService.deactivate(campaignId, campaignCharacterId, operatorId);
        // 移除 = 从这张图上撤走：位置行一并置「已离场」。
        // 不这么做的话，行虽然停用（桌面不再画它），但位置行仍是 ON_MAP，
        // 会继续占格挡人——一个看不见的墙。位置行保留（约定 2），只改状态。
        positionService.leave(card.getCharacterId(), operatorId, null);
        return view;
    }

    /**
     * 把本战役里的一张固定物建筑放到某张图的某一格（店家 / 管理员）。
     *
     * <p>为什么要有这个战役级口子而不是让前端直接调位置端点：地图必须**属于本战役所挂剧本**，
     * 这条判据只有战役上下文能判（位置端点的地图权限是「店家自己的图」，不管战役）。
     *
     * <p>通行属性 / 体力 / 占格仍由位置模块的**同一份实现**判（{@code PositionService#placeForCampaign}）
     * ——固定物建筑跳过 `passable` 与 `move_cost` 的那两条判据在那一处，不在这里重复。
     */
    @Transactional
    public com.flyfish.prd.position.PositionDtos.PositionView placeOnMap(
            String campaignId, String campaignCharacterId, String operatorId,
            String mapId, Integer rowNo, Integer colNo) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);  // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能往自己开的战役里放置固定物建筑");      // 40302
        }
        CampaignCharacterEntity row = campaignCharacterService.requireRowOfCampaign(
                campaignId, campaignCharacterId);                                                  // 40414
        CharacterEntity card = characterService.requireOwnedByAnyKind(
                row.getCharacterId(), operatorId);                                                 // 40302 / 40406
        if (!CharacterKinds.FIXED_BUILDING.equals(card.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "这张卡不是固定物建筑：普通 NPC 的放位在地图编辑「放 NPC」做");               // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能放置固定物建筑");            // 40902
        }
        requireMapOfCampaign(campaignId, mapId);                                                // 40000 / 40407
        // 走「战役级放置」而不是 `place`：地图归属已按本战役剧本判过，
        // 位置端点那层「店家自己的图」会把别人分享的剧本错拒。
        return positionService.placeForCampaign(card.getCharacterId(), mapId, rowNo, colNo);
    }

    /**
     * **调整固定物建筑的生命值**（D164 追加 / 契约 §136）：店家 / 管理员，本战役店家。
     *
     * <p>只改**生效生命值**（走 `CampaignSnapshotManager#writeHealth` 的唯一分流点：
     * 固定物建筑有镜像 → 写副本，实际卡不动）；
     * 生命值归 0 → 本战役行置「不可战斗」，> 0 → 置「可战斗」。
     * `healthPoint` 必须非空、≥ 0，且不超过**生效上限**（上限 ≤ 0 时只校验非负）。
     */
    @Transactional
    public FixedBuildingDtos.FixedBuildingHealthView adjustHealth(
            String campaignId, String campaignCharacterId, String operatorId, Integer healthPoint) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);  // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能调整自己开的战役里固定物建筑的生命值");  // 40302
        }
        CampaignCharacterEntity row = campaignCharacterService.requireRowOfCampaign(
                campaignId, campaignCharacterId);                                                  // 40414
        CharacterEntity card = characterService.requireOwnedByAnyKind(
                row.getCharacterId(), operatorId);                                                 // 40302 / 40406
        if (!CharacterKinds.FIXED_BUILDING.equals(card.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "这张卡不是固定物建筑：普通角色请走战斗 / 治疗流程");                        // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能调整固定物建筑生命值");     // 40902
        }
        if (healthPoint == null || healthPoint < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "healthPoint 必须是 ≥ 0 的整数"); // 40000
        }
        Integer maxHealth = campaignSnapshotManager.maxHealthOf(campaignCharacterId);
        int maxValue = maxHealth == null ? 0 : Math.max(0, maxHealth);
        if (maxValue > 0 && healthPoint > maxValue) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "healthPoint 不能超过生命值上限 " + maxValue);                             // 40000
        }
        LocalDateTime now = LocalDateTime.now();
        campaignSnapshotManager.writeHealth(campaignCharacterId, healthPoint, now);
        String combatStatus = healthPoint == 0
                ? CombatStatuses.UNFIGHTABLE : CombatStatuses.FIGHTABLE;
        jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                + " where campaign_character_id = ?", combatStatus, now, campaignCharacterId);
        return new FixedBuildingDtos.FixedBuildingHealthView(
                campaignCharacterId, healthPoint, maxValue, combatStatus);
    }

    /**
     * **地图编辑里放置固定物建筑**（D164 追加 / 契约 §137）：每次放置新建一个实例，再按位置规则落位。
     *
     * <p>模板可以被反复放置：实例有独立 `character_id`，所以同一张模板能落出多件场景物件。
     * 位置规则（越界 / 同格占用 / 进出建筑）仍走 {@link PositionService#place}；
     * 地图必须是调用者自己的图（位置端点的既有判定）。
     */
    @Transactional
    public com.flyfish.prd.position.PositionDtos.PositionView placeOnMapAsInstance(
            String mapId, String operatorId, String templateCharacterId, Integer rowNo, Integer colNo) {
        CharacterEntity template = characterService.requireOwnedByAnyKind(
                templateCharacterId, operatorId);                              // 40302 / 40406
        if (!CharacterKinds.FIXED_BUILDING.equals(template.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有固定物建筑可以这样放置"); // 40000
        }
        CharacterEntity instance = characterService.createFixedBuildingInstance(template, operatorId);
        // 位置端点会再判一次地图归属（店家自己的图）；失败时连同实例一起回滚。
        return positionService.place(instance.getCharacterId(), operatorId, mapId, rowNo, colNo);
    }

    /**
     * 目标图必须属于**本战役所挂剧本**的某一章（越界 / 不存在 / 别家剧本的图同一个答案 40407）。
     *
     * <p>用 {@code mapId} 为空时报 40000：这是缺参数，不是「看不见这张图」。
     */
    private void requireMapOfCampaign(String campaignId, String mapId) {
        if (mapId == null || mapId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mapId 必填");
        }
        // （批次 159 / 契约 §149.3）：本战役镜像地图 = 本战役所挂剧本里被冻结的图；
        // 实际地图后来删除 / 新增都不影响（删除后镜像仍在，仍可放）。
        if (mirror.mapOfSourceMap(campaignId, mapId) == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND,
                    "这张图不在本战役所挂剧本里，不能放固定物建筑");
        }
    }
}
