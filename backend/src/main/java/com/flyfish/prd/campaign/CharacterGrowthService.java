package com.flyfish.prd.campaign;

import com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterGrowthModels;
import com.flyfish.prd.character.CharacterProgressService;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 战役角色卡的**手动升级 / 属性点加点**服务（批次 84，契约 §81 / 业务规则 §37，D105）。
 *
 * # 为什么单独一个服务而不是塞进 CampaignCharacterService
 *
 * 本批新增的是一组**有权限分流 + 有写入真源分流 + 要写操作日志 + 回执形状统一**的写操作：
 * 实际卡规则在 {@link CharacterProgressService}、副本规则在 {@link CampaignSnapshotManager}，
 * 本类只做「谁能操作 / 落到哪张表 / 记什么日志 / 拼什么回执」。把这四件事混进已有的
 * 629 行 `CampaignCharacterService`（加卡判序 / 启停 / 补发经验）会让两条判序互相污染。
 *
 * # 权限（契约 §81.3，两个端点同一套，控制器**不挂** {@code Roles.SHOP_OR_ADMIN}）
 *
 * 1. 战役不存在 → `40411`（`CAMPAIGN_NOT_FOUND`）；
 * 2. 角色行不属于该战役 → `40414`；
 * 3. 该战役 `shop_id` = 操作者 → 放行（可操作本战役**全部**角色，NPC + 玩家卡）；
 * 4. 否则操作者 = 该角色卡 `user_id` → 放行（玩家操作**自己的**卡）；
 * 5. 否则操作者是店家 / 管理员但不是本战役店家 → `40302`；其余 → `40411`。
 *
 * 第 4 步的「该角色卡 `user_id`」对 NPC 副本取**来源实际卡**的卡主：镜像是店家放进战役的 NPC，
 * 它的卡主是店家自己；这条判定与「玩家只能操作自己的卡」是同一句话。
 *
 * # 写入真源（应用层校验第 87 条，契约 §81.1）
 *
 * 分流**沿用** {@link CampaignSnapshotManager#requireCard}（该类的同一判据也是第 86 条的唯一实现）：
 * 有启用副本的 NPC → 副本行 `T_CAMPAIGN_CHARACTER_SNAPSHOT`；玩家卡 → 实际卡 `T_CHARACTER`。
 * **本类不自己判 `character_kind`**，也不写任何数值列——规则落点各回各家。
 *
 * # 操作日志（契约 §81.3）
 *
 * 升级写 `CHAR_LEVEL_UP`、加点写 `CHAR_ATTR_ALLOCATE`（`target_type = CAMPAIGN_CHARACTER`、
 * `target_id = campaignCharacterId`）；`detail` 带前后值，`characterId` 是**实际角色卡 id**
 * （与 `CHAR_EXP_ADJUST` / `BATTLE_EXP_GRANT` 的既有口径一致）。
 */
@Service
public class CharacterGrowthService {

    private final CampaignRepository campaignRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CharacterRepository characterRepository;
    private final UserRepository userRepository;
    private final OperationLogService operationLogService;
    private final CampaignSnapshotManager campaignSnapshotManager;
    private final CharacterProgressService characterProgressService;

    public CharacterGrowthService(CampaignRepository campaignRepository,
                                  CampaignCharacterRepository campaignCharacterRepository,
                                  CharacterRepository characterRepository,
                                  UserRepository userRepository,
                                  OperationLogService operationLogService,
                                  CampaignSnapshotManager campaignSnapshotManager,
                                  CharacterProgressService characterProgressService) {
        this.campaignRepository = campaignRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.userRepository = userRepository;
        this.operationLogService = operationLogService;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.characterProgressService = characterProgressService;
    }

    /**
     * 手动升级（契约 §81.3）：每条**达门槛的轨各 +1 级**；角色轨升级发 5 点未分配属性点并重算上限
     * （当前值不动）；两轨都不可升 → `40958`（一个字段都不写）。
     */
    @Transactional
    public CampaignCharacterDtos.CharacterGrowthView levelUp(String campaignId, String campaignCharacterId,
                                                             String operatorId) {
        GrowthTarget target = requireGrowthAccess(campaignId, campaignCharacterId, operatorId);
        CharacterGrowthModels.Change change = target.isSnapshot()
                ? campaignSnapshotManager.levelUp(campaignCharacterId, LocalDateTime.now())
                : characterProgressService.levelUp(target.characterId());

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("campaignId", campaignId);
        detail.put("characterId", target.characterId());
        detail.put("roleLevelBefore", change.before().level());
        detail.put("roleLevelAfter", change.after().level());
        detail.put("roleLevelsGained", change.levelsGained());
        detail.put("professionLevelBefore", change.before().professionLevel());
        detail.put("professionLevelAfter", change.after().professionLevel());
        detail.put("professionLevelsGained", change.professionLevelsGained());
        detail.put("attrPointBefore", change.before().attrPoint());
        detail.put("attrPointAfter", change.after().attrPoint());
        operationLogService.record(operatorId, OperationLogActions.CHAR_LEVEL_UP,
                OperationLogActions.TARGET_CAMPAIGN_CHARACTER, campaignCharacterId, detail);

        return toView(campaignCharacterId, target, change);
    }

    /**
     * 属性点加点（契约 §81.3）：五项增量（每项可空、给了 ≥ 1 的整数、至少一项）；
     * 五项未初始化 / 增量非法 / 加后超上限 → `40000`；点数不足 → `40959`。
     * 通过后属性 += 增量、点数 -= 合计、重算三项上限（当前值不变）。
     */
    @Transactional
    public CampaignCharacterDtos.CharacterGrowthView allocateAttributes(
            String campaignId, String campaignCharacterId, String operatorId,
            CampaignCharacterDtos.AttributeAllocationRequest request) {
        GrowthTarget target = requireGrowthAccess(campaignId, campaignCharacterId, operatorId);
        CharacterGrowthModels.AttributeDeltas deltas = parseDeltas(request);
        CharacterGrowthModels.Change change = target.isSnapshot()
                ? campaignSnapshotManager.allocateAttributes(
                        campaignCharacterId, deltas, LocalDateTime.now())
                : characterProgressService.allocateAttributes(target.characterId(), deltas);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("campaignId", campaignId);
        detail.put("characterId", target.characterId());
        detail.put("strengthBefore", change.before().strength());
        detail.put("strengthAfter", change.after().strength());
        detail.put("constitutionBefore", change.before().constitution());
        detail.put("constitutionAfter", change.after().constitution());
        detail.put("spiritBefore", change.before().spirit());
        detail.put("spiritAfter", change.after().spirit());
        detail.put("agilityBefore", change.before().agility());
        detail.put("agilityAfter", change.after().agility());
        detail.put("charmBefore", change.before().charm());
        detail.put("charmAfter", change.after().charm());
        detail.put("attrPointBefore", change.before().attrPoint());
        detail.put("attrPointAfter", change.after().attrPoint());
        operationLogService.record(operatorId, OperationLogActions.CHAR_ATTR_ALLOCATE,
                OperationLogActions.TARGET_CAMPAIGN_CHARACTER, campaignCharacterId, detail);

        return toView(campaignCharacterId, target, change);
    }

    // ==================== 权限与分流（唯一实现） ====================

    /** 一次成长操作的目标与生效卡面（权限判完后的结果，供两处写路径与回执共用）。 */
    private record GrowthTarget(CampaignSnapshotManager.EffectiveCard card,
                                String characterId, String characterName) {

        boolean isSnapshot() {
            return card.kind() == CampaignSnapshotManager.EffectiveCard.Kind.SNAPSHOT;
        }
    }

    /**
     * 契约 §81.3 的权限判序 + 写入真源分流：先查战役（`40411`）→ 角色行属于该战役（`40414`）
     * → 取生效卡面（{@link CampaignSnapshotManager#requireCard}，第 87 条分流）→ 店家或卡主放行，
     * 否则店家 / 管理员 `40302`、其余 `40411`。
     */
    private GrowthTarget requireGrowthAccess(String campaignId, String campaignCharacterId,
                                             String operatorId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));        // 40411
        campaignCharacterRepository.findInCampaign(campaignId, campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND)); // 40414

        CampaignSnapshotManager.EffectiveCard card =
                campaignSnapshotManager.requireCard(campaignCharacterId);
        String cardOwnerId = ownerOf(card);
        boolean isCampaignShop = campaign.getShopId() != null && campaign.getShopId().equals(operatorId);
        if (!isCampaignShop && !operatorId.equals(cardOwnerId)) {
            if (isShopOrAdmin(operatorId)) {
                throw new BizException(ErrorCode.NOT_OWNER, "只能操作自己开的战役下的角色卡");  // 40302
            }
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                          // 40411
        }
        String characterName = card.kind() == CampaignSnapshotManager.EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getCharacterName()
                : card.actual().getCharacterName();
        return new GrowthTarget(card, card.characterId(), characterName);
    }

    /**
     * 生效卡面背后的**实际角色卡卡主**：玩家卡直接取实际卡；NPC 副本取来源角色卡
     * （副本行只存 `source_character_id`，卡主是那张实际卡的 `user_id`）。
     */
    private String ownerOf(CampaignSnapshotManager.EffectiveCard card) {
        if (card.kind() == CampaignSnapshotManager.EffectiveCard.Kind.ACTUAL) {
            return card.actual().getUserId();
        }
        return characterRepository.findById(card.characterId())
                .map(CharacterEntity::getUserId)
                .orElse(null);
    }

    /** 店家 / 管理员判定（与 {@code CampaignCharacterService#requireCampaignForShopWrite} 同口径）。 */
    private boolean isShopOrAdmin(String userId) {
        return userRepository.findById(userId)
                .map(UserEntity::getUserType)
                .map(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type))
                .orElse(false);
    }

    // ==================== 请求解析（五项增量） ====================

    /**
     * 把请求体解析成五项增量：**每项可空**（没给 = 0）；给了必须是 **≥ 1 的整数**；
     * **至少给一项**，否则 `40000`。未知字段 Jackson 默认忽略（「未知字段不处理」）。
     *
     * 声明成 {@code Object} 的理由与 {@code ExpAdjustRequest#amount} 一致：
     * 非法类型必须落 `40000`，而不是反序列化阶段兜底成 `50000`。
     */
    private CharacterGrowthModels.AttributeDeltas parseDeltas(
            CampaignCharacterDtos.AttributeAllocationRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "至少要给一项属性增量");
        }
        CharacterGrowthModels.AttributeDeltas deltas = new CharacterGrowthModels.AttributeDeltas(
                requireDelta(request.strength(), "strength"),
                requireDelta(request.constitution(), "constitution"),
                requireDelta(request.spirit(), "spirit"),
                requireDelta(request.agility(), "agility"),
                requireDelta(request.charm(), "charm"));
        if (deltas.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "至少要给一项属性增量");
        }
        return deltas;
    }

    /**
     * 单项增量：**缺省（`null`）原样返回 `null`**（= 没给，不是 0——「至少一项」的判据依赖这个区分）；
     * 给了必须是 **≥ 1 的整数**，否则 `40000`。
     */
    private Integer requireDelta(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        int value;
        if (raw instanceof Integer number) {
            value = number;
        } else if (raw instanceof Long number) {
            if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, field + " 超出整型范围");
            }
            value = number.intValue();
        } else if (raw instanceof Short number) {
            value = number.intValue();
        } else if (raw instanceof Byte number) {
            value = number.intValue();
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是 ≥ 1 的整数");
        }
        if (value < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是 ≥ 1 的整数");
        }
        return value;
    }

    // ==================== 回执装配（两个端点同一形状） ====================

    /** 把「一次操作的前后状态」装配成契约 §81.3 的 `CharacterGrowthView`。 */
    private CampaignCharacterDtos.CharacterGrowthView toView(String campaignCharacterId,
                                                             GrowthTarget target,
                                                             CharacterGrowthModels.Change change) {
        CharacterGrowthModels.State before = change.before();
        CharacterGrowthModels.State after = change.after();
        return new CampaignCharacterDtos.CharacterGrowthView(
                campaignCharacterId, target.characterId(), target.characterName(),
                after.level(), before.level(), after.level(), change.levelsGained(),
                before.professionLevel(), after.professionLevel(), change.professionLevelsGained(),
                after.exp(), after.professionExp(),
                before.attrPoint(), after.attrPoint(),
                attributeValues(before), attributeValues(after),
                characterProgressService.attrCapOf(after.level()),
                after.maxHealthPoint(), after.maxSpiritPoint(), after.maxStaminaPoint());
    }

    private static CampaignCharacterDtos.AttributeValues attributeValues(
            CharacterGrowthModels.State state) {
        return new CampaignCharacterDtos.AttributeValues(
                state.strength(), state.constitution(), state.spirit(),
                state.agility(), state.charm());
    }
}
