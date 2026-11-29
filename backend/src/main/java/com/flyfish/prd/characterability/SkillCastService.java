package com.flyfish.prd.characterability;

import com.flyfish.prd.battle.BattleBuffSources;
import com.flyfish.prd.character.CharacterUseAccess;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 施放技能（D53，契约 §39.5；D56 起战斗外施放**生成角色状态**，契约 §41）。
 *
 * 三条入口共用 {@link #prepareCast}（前置 + 扣点）：
 *
 * 1. **战斗外（角色卡范围）**（{@link #cast}，`POST /api/characters/{characterId}/skills/{characterSkillId}/cast`）：
 *    扣点后为**该角色**生成 `T_CHARACTER_STATE`（目标恒为自己），写 `SKILL_CAST` 操作日志；返回带 `states` 的视图。
 * 2. **战斗外（战役内指名目标）**（{@link #castInCampaign}，契约 §41 新增）：
 *    消耗从**施放者卡**扣、状态写在**目标卡**上；归属 / 权限判定见 {@link CharacterUseAccess#requireCampaignUse}。
 * 3. **战斗内**（`BattleService` 的 `SKILL_CAST` 行动）：调用 {@link #prepareCast} 后，
 *    再要求「有可施放效果行 / 有 `T_SKILL_BUFF` 行 / 技能基础伤害 > 0」三者之一（否则 `40938`），
 *    用 {@link #requireBattleEffects} 拿到效果行、由 `BattleService` 生成 `T_BATTLE_BUFF` 并写行动记录；
 *    **战斗内不写 `T_CHARACTER_STATE`**（§41.4 第 5 条）。
 *    （批次 118）`damage_value > 0` 时同一次施放还要**逐目标结算技能伤害**，公式与 `SKILL_DAMAGE`
 *    共用 `BattleService` 的那份实现；{@link #hasDamageValue} 是这道闸门的唯一读口。
 * 4. **战役内多目标施放**（批次 79 / D99 契约 §76.4 第 3 条）：{@link #prepareCampaignCast}
 *    （权限锚定 + 前置 + **点数只扣一次**）+ {@link #castInCampaignToMany}（**逐目标**生成角色状态 +
 *    逐目标审计）。{@link #cast} / {@link #castInCampaign} 保持原签名与原行为。
 *
 * # 校验顺序（§39.5 第 1–2 条 + 契约 §40 的「被动不得施放」，顺序本身就是判据）
 *
 * 1. 技能定义存在（`40423`）且 `status = ENABLED`（否则 `40423`）；
 * 2. **被动技能不得施放**（§40.4 第 7 条）：定义 `skill_type = PASSIVE` → `40938`；
 * 3. 角色已拥有该技能且 `T_CHARACTER_SKILL.status = EQUIPPED`（否则 `40000`「技能未装配」）；
 * 4. 按定义扣点：`cost_amount = 0` / 类型为空 → 不扣；`PROFESSION` → `profession_point`、
 *    `MIND` → `mind_point`；不足 → `40937`；扣到 0 为止，**不得为负**；
 * 5. 生成角色状态（战斗外）/ 战斗增益（战斗内）前：`buff_duration_rounds ≥ 1` 且有效果行，否则 `40938`；
 *    **批次 118 起**再放行「有 `T_SKILL_BUFF` 行」与「`T_SKILL.damage_value > 0`」两种情况
 *    （三者都空才 `40938`）；**点数已在第 4 步扣减，失败整笔回滚**（§41.4 第 1 条）。
 *
 * 「定义停用」也是 `40423` 而不是 `40000`：§39.5 第 1 条把两者写在同一句里
 * （与「授予 / 装配」时定义停用 → `40000` 的口径不同，那两条在 §37.4）。
 */
@Service
public class SkillCastService {

    /** 字典 {@code POINT_TYPE} 的两个码值（§39.5 第 2 条）：只有它们对应可扣的点数池。 */
    private static final String POINT_PROFESSION = "PROFESSION";
    private static final String POINT_MIND = "MIND";
    /** 精神值也是可扣的当前值池（契约 §39.6；战役内走镜像双轨）。 */
    private static final String POINT_SPIRIT = "SPIRIT";

    /** 消耗类型「生命值 / 精神值」（契约 §107：只有这两种允许按上限比例）。 */
    private static final String COST_TYPE_HEALTH = "HEALTH";
    /** 体力点（批次 128 / D159）：只允许固定数量，按上限比例在保存侧即被拒。 */
    private static final String COST_TYPE_STAMINA = "STAMINA";

    /** 数量口径「按上限比例」（契约 §107）。 */
    private static final String COST_MODE_PERCENT = "PERCENT";

    /**
     * 字典 {@code SKILL_TYPE} 的「被动」（§40.4 第 7 条）：
     * **被动技能装配即生效，不得施放**——放进来就 `40938`（`SKILL_NOT_CASTABLE`）。
     */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** 可施放效果行的属性码白名单（字典 {@code CHAR_ATTR} 的五个码值，§39.5 第 3 条）。 */
    private static final List<String> CHAR_ATTR_CODES = List.of(
            "STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM");

    private final CharacterSkillRepository characterSkillRepository;
    private final CharacterStateRepository characterStateRepository;
    private final CharacterUseAccess characterUseAccess;
    private final OperationLogService operationLogService;
    private final JdbcTemplate jdbc;
    /**
     * （D95 双轨）扣点也要按卡面所在侧落库：NPC 落副本、玩家卡落实际卡。
     * 有无战役上下文用 {@code campaignCharacterId} 是否为空区分。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;
    /**
     * 战役技能冷却（契约 §128.4）：战役内两条施放入口（单目标 / 多目标）在**扣点之前**判 40965，
     * 施放成功后起冷却；角色卡范围的施放不经过它（无回合概念，§128.4 效力边界）。
     */
    private final com.flyfish.prd.campaignskillcooldown.CampaignSkillCooldownService campaignSkillCooldownService;

    public SkillCastService(CharacterSkillRepository characterSkillRepository,
                            CharacterStateRepository characterStateRepository,
                            CharacterUseAccess characterUseAccess,
                            OperationLogService operationLogService,
                            JdbcTemplate jdbc,
                            com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                            com.flyfish.prd.campaignskillcooldown.CampaignSkillCooldownService campaignSkillCooldownService) {
        this.characterSkillRepository = characterSkillRepository;
        this.characterStateRepository = characterStateRepository;
        this.characterUseAccess = characterUseAccess;
        this.operationLogService = operationLogService;
        this.jdbc = jdbc;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.campaignSkillCooldownService = campaignSkillCooldownService;
    }

    /** 一次施放的「前置 + 扣减」结果（战斗内外共用的中间值；契约 §39.6）。 */
    public record CastInfo(
            String skillId,
            String skillName,
            List<CharacterAbilityDtos.SkillCostResult> costs,
            Integer buffDurationRounds) {
    }

    /** 一条可施放的效果行（`T_ATTR_VALUE`，`owner_type = SKILL`）。 */
    public record SkillEffect(String attrCode, Integer numValue) {
    }

    /**
     * **战斗外**施放技能（卡主，或该角色未结束战役的店家；目标 = 该角色本人）。
     *
     * 权限判定见 {@link CharacterUseAccess}（`40406` / `40302`）；行不存在 / 不属于该卡 → `40424`；
     * 之后按 §39.5 第 1、2 条判并扣点，再按 **§41.4 第 1 条**要求 `buff_duration_rounds ≥ 1`
     * 且有可施放效果行（否则 `40938`，**整笔回滚、点数不白扣**），最后按每条效果行生成
     * `T_CHARACTER_STATE`（战斗外目标恒为施放者本人）并写 `SKILL_CAST` 操作日志。
     *
     * 返回的 `states` 是**本次新生成**的状态行（§41.3）。
     */
    @Transactional
    public CharacterAbilityDtos.SkillCastView cast(String characterId, String characterSkillId,
                                                   List<CharacterAbilityDtos.CostItemChoice> costItems,
                                                   String userId) {
        characterUseAccess.requireUsable(characterId, userId, "施放技能");   // 40406 / 40302
        CharacterSkillEntity row = characterSkillRepository
                .findByCharacterSkillIdAndCharacterId(characterSkillId, characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ABILITY_NOT_FOUND));   // 40424
        CastInfo info = prepareCast(characterId, row.getSkillId(), null, costItems);   // 40423 / 40000 / 40937
        List<SkillEffect> effects = requireStateEffects(info.skillId(), info.buffDurationRounds());  // 40938
        List<CharacterStateDtos.CharacterStateView> states = createStates(characterId, null, info, effects);

        recordCastLog(userId, characterId, info, null);
        return new CharacterAbilityDtos.SkillCastView(
                characterId, characterSkillId, info.skillId(), info.skillName(),
                info.costs(), states);
    }

    /**
     * **战役内**施放技能（§41.3 第 3 行）：给**本战役任意在用的角色卡**挂角色状态。
     *
     * 归属 / 权限判定见 {@link CharacterUseAccess#requireCampaignUse}（`40000` / `40411` / `40414` / `40302`）；
     * 路径里的 `characterSkillId` 不属于施放者 → `40000`（§41.4 第 8 条，与「技能未装配」同类）；
     * 之后与战斗外同一套前置 + 扣点（`40423` / `40938` 被动 / `40000` / `40937`）、
     * 同一套「持续回合 ≥ 1 且有效果行」（`40938`）；**点数从施放者卡扣、状态写在目标卡上**。
     *
     * 返回 `SkillCastView`：`characterId` = **施放者**，`states[].characterId` = **目标**（§41.3 视图口径）。
     */
    @Transactional
    public CharacterAbilityDtos.SkillCastView castInCampaign(String campaignId,
                                                             String casterCampaignCharacterId,
                                                             String characterSkillId,
                                                             String targetCampaignCharacterId,
                                                             List<CharacterAbilityDtos.CostItemChoice> costItems,
                                                             String userId) {
        CharacterUseAccess.CampaignUseContext context = characterUseAccess.requireCampaignUse(
                campaignId, casterCampaignCharacterId, targetCampaignCharacterId, userId, "施放技能");
        CharacterSkillEntity row = characterSkillRepository
                .findByCharacterSkillIdAndCharacterId(characterSkillId, context.casterCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID,
                        "施放者没有这条技能记录（技能未装配）"));                        // 40000
        // 契约 §128.4：冷却闸在**扣点之前**（定义 / 被动 / 已装配之后）——还在冷却 → 40965。
        int cooldownRoundNo = campaignSkillCooldownService.campaignRoundNo(campaignId);
        campaignSkillCooldownService.requireReady(campaignId, casterCampaignCharacterId,
                row.getSkillId(), cooldownRoundNo);
        CastInfo info = prepareCast(context.casterCharacterId(), row.getSkillId(),
                casterCampaignCharacterId, costItems);
        // 施放成功即起冷却（同一事务；后续任何一步失败都会连它一起回滚）。
        campaignSkillCooldownService.startCooldown(campaignId, casterCampaignCharacterId,
                row.getSkillId(), cooldownRoundNo);
        List<SkillEffect> effects = requireStateEffects(info.skillId(), info.buffDurationRounds());  // 40938
        List<CharacterStateDtos.CharacterStateView> states =
                createStates(context.targetCharacterId(), targetCampaignCharacterId, info, effects);

        recordCastLog(userId, context.targetCharacterId(), info, new CampaignCastRef(
                campaignId, casterCampaignCharacterId, targetCampaignCharacterId));
        return new CharacterAbilityDtos.SkillCastView(
                context.casterCharacterId(), characterSkillId, info.skillId(), info.skillName(),
                info.costs(), states);
    }

    /**
     * **战役内多目标施放的前置结果**（批次 79 / D99 契约 §76.4 第 3 条）：
     * 权限 / 前置校验 / **点数只扣一次** / 效果行都在这份 plan 里，逐目标生成状态由
     * {@link #castInCampaignToMany} 做。
     */
    public record CampaignCastPlan(
            String campaignId,
            String casterCampaignCharacterId,
            String casterCharacterId,
            String characterSkillId,
            CastInfo info,
            List<SkillEffect> effects) {
    }

    /** 一次多目标施放里的一个作用对象（角色卡 + 战役角色卡）。 */
    public record CastTarget(String targetCharacterId, String targetCampaignCharacterId) {
    }

    /**
     * **战役内多目标施放的「权限 + 前置 + 扣点一次」**（契约 §76.4 第 3 条）：
     *
     * - 归属 / 权限判定见 {@link CharacterUseAccess#requireCampaignUse}
     *   （`40000` / `40411` / `40414` / `40302`）；锚点取**作用集合排序第一条**的目标
     *   （目标卡的卡主不设限，所以锚点不影响判定结果）；
     * - 路径里的 `characterSkillId` 不属于施放者 → `40000`（§41.4 第 8 条）；
     * - 前置 + 扣点只做**一次**（{@link #prepareCast}），`40938` 判据同单目标口径。
     */
    @Transactional
    public CampaignCastPlan prepareCampaignCast(String campaignId,
                                                String casterCampaignCharacterId,
                                                String characterSkillId,
                                                String anchorTargetCampaignCharacterId,
                                                List<CharacterAbilityDtos.CostItemChoice> costItems,
                                                String userId) {
        CharacterUseAccess.CampaignUseContext context = characterUseAccess.requireCampaignUse(
                campaignId, casterCampaignCharacterId, anchorTargetCampaignCharacterId, userId, "施放技能");
        CharacterSkillEntity row = characterSkillRepository
                .findByCharacterSkillIdAndCharacterId(characterSkillId, context.casterCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID,
                        "施放者没有这条技能记录（技能未装配）"));                        // 40000
        // 契约 §128.4：多目标施放同样在**扣点之前**判冷却（多点施放只起一次冷却）。
        int cooldownRoundNo = campaignSkillCooldownService.campaignRoundNo(campaignId);
        campaignSkillCooldownService.requireReady(campaignId, casterCampaignCharacterId,
                row.getSkillId(), cooldownRoundNo);
        CastInfo info = prepareCast(context.casterCharacterId(), row.getSkillId(),
                casterCampaignCharacterId, costItems);
        campaignSkillCooldownService.startCooldown(campaignId, casterCampaignCharacterId,
                row.getSkillId(), cooldownRoundNo);
        List<SkillEffect> effects = requireStateEffects(info.skillId(), info.buffDurationRounds());  // 40938
        return new CampaignCastPlan(campaignId, casterCampaignCharacterId,
                context.casterCharacterId(), characterSkillId, info, effects);
    }

    /**
     * **战役内多目标施放入口**（契约 §76.4 第 3 条）：对作用集合内每个目标按效果行生成一套
     * `T_CHARACTER_STATE`（每条效果行一条）并**逐目标写施放审计日志**；点数已在
     * {@link #prepareCampaignCast} 扣过，这里不再扣。
     */
    @Transactional
    public void castInCampaignToMany(CampaignCastPlan plan, List<CastTarget> targets, String userId) {
        for (CastTarget target : targets) {
            createStates(target.targetCharacterId(), target.targetCampaignCharacterId(),
                    plan.info(), plan.effects());
            recordCastLog(userId, target.targetCharacterId(), plan.info(), new CampaignCastRef(
                    plan.campaignId(), plan.casterCampaignCharacterId(), target.targetCampaignCharacterId()));
        }
    }

    /**
     * 前置校验 + 扣点的**唯一实现**（战斗内外共用；§39.5 第 1、2 条）。
     *
     * 只判「定义启用 / 不是被动技能 / 已装配 / 点数够」并扣点；战斗内额外要求（`40938`）
     * 与增益生成由调用方做。
     * 不消耗点数时 `pointType` / `pointBefore` / `pointAfter` 为 `null`（没有被动用的点数池）。
     */
    @Transactional
    public CastInfo prepareCast(String characterId, String skillId) {
        return prepareCast(characterId, skillId, null, null);
    }

    /**
     * 同上，外加**战役上下文**（D95 双轨）：给了 {@code campaignCharacterId} 时，
     * 「读点数 / 扣点数」走 {@code CampaignSnapshotManager}（NPC 副本 / 玩家实际卡）；
     * 不给（角色卡侧战斗外施放）走原 `T_CHARACTER` 路径。
     */
    @Transactional
    public CastInfo prepareCast(String characterId, String skillId, String campaignCharacterId,
                                List<CharacterAbilityDtos.CostItemChoice> itemChoices) {
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillId 必填");   // 40000
        }
        SkillRow skill = skillRow(skillId);
        if (skill == null || !SkillStatuses.ENABLED.equals(skill.status())) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND, "技能定义不存在或已停用");   // 40423
        }
        // 契约 §40.4 第 7 条：被动技能**不得施放**（装配即生效）→ 40938。
        // 只按字典 SKILL_TYPE 判定，不按技能名 / 效果行内容猜（§40.7 效力边界 ⑥）；
        // 放在「定义存在且启用」之后、「已装配」之前：这是定义自身的属性，与角色装配状态无关。
        if (SKILL_TYPE_PASSIVE.equals(skill.skillType())) {
            throw new BizException(ErrorCode.SKILL_NOT_CASTABLE,
                    "被动技能装配即生效，不能施放");                                       // 40938
        }

        // 已装配（§39.5 第 1 条；未装配 → 40000）
        Integer equipped = jdbc.queryForObject(
                "select count(*) from public.t_character_skill"
                        + " where character_id = ? and skill_id = ? and status = ?",
                Integer.class, characterId, skillId, SkillHoldStatuses.EQUIPPED);
        if (equipped == null || equipped == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "技能未装配，不能施放");     // 40000
        }

        // 扣减（契约 §39.6）：没有消耗行 = 不消耗；逐条按类型扣（资源 / 生命 / 精神 / 物品）
        List<CharacterAbilityDtos.SkillCostResult> costs =
                deductCosts(characterId, skill.skillId(), campaignCharacterId, itemChoices);
        return new CastInfo(skill.skillId(), skill.skillName(), costs, skill.buffDurationRounds());
    }

    /**
     * 战斗内施放要求的**可施放效果行**（§39.5 第 3 条）：没有 → `40938`。
     *
     * 只认 `T_ATTR_VALUE` 里 `owner_type = SKILL`、`owner_id = skill_id`、启用、且
     * `attr_code ∈ CHAR_ATTR` 的行（§39.5 第 4 条：按每条效果行生成一条 `T_BATTLE_BUFF`）。
     *
     * **（契约 §78.6 / 业务规则 §35 R7）**：技能有增减益行（`T_SKILL_BUFF`）时**放行**——
     * 返回空列表 = 这个技能是「纯增减益技能」，`T_BATTLE_BUFF` 按实际效果行生成（没有就不生成）；
     * 没有增减益行时旧口径逐字不变。
     *
     * **（批次 118）**：`T_SKILL.damage_value > 0` 的**纯伤害技能**同样放行——它不生成增益，
     * 同一次施放由 `BattleService` 逐目标结算技能伤害；三者都空才 `40938`。
     */
    @Transactional(readOnly = true)
    public List<SkillEffect> requireBattleEffects(String skillId) {
        List<SkillEffect> effects = effectRows(skillId);
        if (effects.isEmpty() && !hasBuffRows(skillId) && !hasDamageValue(skillId)) {
            throw new BizException(ErrorCode.SKILL_NOT_CASTABLE);   // 40938
        }
        return effects;
    }

    /**
     * **本技能有没有增减益行**（`T_SKILL_BUFF`；契约 §78.6 / 业务规则 §35 R7）。
     *
     * 有行 → 施放闸门 `40938` 放行（旧属性效果行 / `buff_duration_rounds` 都可以为空，
     * 否则做不出「纯增减益技能」）；没有行时旧判据逐字不变。
     * 这里是「可放性」判据的**唯一实现**，{@link #requireStateEffects} /
     * {@link #requireBattleEffects} 与 `BattleService` 的战斗内分支都调它。
     */
    @Transactional(readOnly = true)
    public boolean hasBuffRows(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_skill_buff where skill_id = ?",
                Integer.class, skillId);
        return count != null && count > 0;
    }

    /**
     * **这个技能的技能基础伤害是否 > 0**（`T_SKILL.damage_value`；`NULL` / 缺列按 **0** 读）。
     *
     * 施放闸门的第三道放行条件（批次 118）：`damage_value > 0` 的技能即使没有属性效果行、
     * 没有增减益行、`buff_duration_rounds ≤ 0` 也**可以施放**——同一次施放会结算技能伤害。
     * 与 {@link #hasBuffRows} 同为「可放性」判据的唯一实现，`BattleService` 的战斗内分支也调它。
     */
    @Transactional(readOnly = true)
    public boolean hasDamageValue(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return false;
        }
        List<Integer> values = jdbc.query(
                "select damage_value from public.t_skill where skill_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), skillId);
        return !values.isEmpty() && values.get(0) != null && values.get(0) > 0;
    }

    /**
     * 生成角色状态的前置（§41.4 第 1 条）：`buff_duration_rounds ≥ 1` 且**有效果行**，
     * 否则 `40938`。与战斗内 {@link #requireBattleEffects} 是同一组判据，只是错误信息按「状态」措辞。
     *
     * **（契约 §78.6 / 业务规则 §35 R7）**：技能有增减益行时两关都放行——
     * 返回空列表 = 不生成 `T_CHARACTER_STATE`（增减益由增减益管理器在战役内落地）；
     * 没有增减益行时旧口径逐字不变。
     *
     * **（批次 118）**：`T_SKILL.damage_value > 0` 的纯伤害技能同样放行——
     * 返回空列表 = 不生成角色状态，同一次施放的伤害由 `BattleService` 结算；三者都空才 `40938`。
     *
     * 点数此时**已经扣减**（`prepareCast` 先执行）；抛异常时整笔事务回滚，点数不会白扣。
     */
    @Transactional(readOnly = true)
    public List<SkillEffect> requireStateEffects(String skillId, Integer buffDurationRounds) {
        boolean buffRows = hasBuffRows(skillId);
        boolean damageValue = hasDamageValue(skillId);
        if (buffDurationRounds == null || buffDurationRounds < 1) {
            if (!buffRows && !damageValue) {
                throw new BizException(ErrorCode.SKILL_NOT_CASTABLE,
                        "技能定义没有配置增益持续回合（buff_duration_rounds ≤ 0），不能生成角色状态");   // 40938
            }
            // 纯增减益 / 纯伤害技能：不生成角色状态（增减益由管理器挂载，伤害由行动结算）
            return List.of();
        }
        List<SkillEffect> effects = effectRows(skillId);
        if (effects.isEmpty() && !buffRows && !damageValue) {
            throw new BizException(ErrorCode.SKILL_NOT_CASTABLE,
                    "技能没有可施放的效果行，不能生成角色状态");                                    // 40938
        }
        return effects;
    }

    /**
     * 按技能效果行为**目标角色卡**生成角色状态行（§41.4 第 1、4 条）：
     * 每条效果行一条 `T_CHARACTER_STATE`（`source_type = SKILL`、`source_id = skill_id`、
     * `remaining_rounds = 定义值`、`status = ACTIVE`）；**重复施放叠加新行，不合并、不设层数上限**。
     */
    private List<CharacterStateDtos.CharacterStateView> createStates(
            String targetCharacterId, String targetCampaignCharacterId,
            CastInfo info, List<SkillEffect> effects) {
        LocalDateTime now = LocalDateTime.now();
        List<CharacterStateDtos.CharacterStateView> states = new ArrayList<>(effects.size());
        // （D161，批次 137）：战役内 NPC 的状态写**状态副本**（实际卡不动）；玩家卡 / 战斗外仍写实际卡。
        boolean mirror = targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()
                && campaignSnapshotManager.hasSnapshot(targetCampaignCharacterId);
        for (SkillEffect effect : effects) {
            String stateId = UserService.newId();
            if (mirror) {
                jdbc.update("insert into public.t_campaign_character_state_snapshot"
                                + " (campaign_character_state_snapshot_id, campaign_character_id, source_state_id,"
                                + " attr_code, modifier_value, source_type, source_id, remaining_rounds, status,"
                                + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        stateId, targetCampaignCharacterId, stateId, effect.attrCode(), effect.numValue(),
                        BattleBuffSources.SKILL, info.skillId(), info.buffDurationRounds(),
                        CharacterStates.ACTIVE, now, now);
                states.add(new CharacterStateDtos.CharacterStateView(
                        stateId, targetCharacterId, effect.attrCode(), effect.numValue(),
                        BattleBuffSources.SKILL, info.skillId(), info.skillName(),
                        info.buffDurationRounds(), CharacterStates.ACTIVE, now));
            } else {
                CharacterStateEntity state = new CharacterStateEntity();
                state.setStateId(stateId);
                state.setCharacterId(targetCharacterId);
                state.setAttrCode(effect.attrCode());
                state.setModifierValue(effect.numValue());
                state.setSourceType(BattleBuffSources.SKILL);
                state.setSourceId(info.skillId());
                state.setRemainingRounds(info.buffDurationRounds());
                state.setStatus(CharacterStates.ACTIVE);
                state.setCreatedAt(now);
                state.setUpdatedAt(now);
                characterStateRepository.save(state);
                states.add(CharacterStateDtos.CharacterStateView.of(state, info.skillName()));
            }
        }
        return states;
    }

    /**
     * 施放审计（§41.4 第 8 条）：角色卡范围的施放沿用（契约 §39）的 detail 五字段；
     * 战役内施放额外带 `campaignId` / 双方 `campaignCharacterId`，`target` 都是**目标角色卡**。
     */
    private void recordCastLog(String operatorId, String targetCharacterId, CastInfo info,
                               CampaignCastRef campaignRef) {
        Map<String, Object> detail = new LinkedHashMap<>();
        if (campaignRef != null) {
            detail.put("campaignId", campaignRef.campaignId());
            detail.put("casterCampaignCharacterId", campaignRef.casterCampaignCharacterId());
            detail.put("targetCampaignCharacterId", campaignRef.targetCampaignCharacterId());
        }
        detail.put("skillId", info.skillId());
        List<Map<String, Object>> costDetails = new ArrayList<>();
        for (CharacterAbilityDtos.SkillCostResult cost : info.costs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("costType", cost.costType());
            item.put("amountMode", cost.amountMode());
            item.put("costAmount", cost.costAmount());
            item.put("amount", cost.amount());
            item.put("before", cost.before());
            item.put("after", cost.after());
            item.put("itemId", cost.itemId());
            item.put("itemName", cost.itemName());
            item.put("characterItemId", cost.characterItemId());
            costDetails.add(item);
        }
        detail.put("costs", costDetails);
        operationLogService.record(operatorId, OperationLogActions.SKILL_CAST,
                OperationLogActions.TARGET_CHARACTER, targetCharacterId, detail);
    }

    /** 战役内施放日志要带的三个上下文 id（角色卡范围的施放传 {@code null}）。 */
    private record CampaignCastRef(String campaignId, String casterCampaignCharacterId,
                                   String targetCampaignCharacterId) {
    }

    // ---------- 取值 ----------

    private SkillRow skillRow(String skillId) {
        return jdbc.query(
                "select skill_id, skill_name, skill_type, status, buff_duration_rounds"
                        + " from public.t_skill where skill_id = ?",
                rs -> rs.next() ? new SkillRow(
                        rs.getString("skill_id"), rs.getString("skill_name"),
                        rs.getString("skill_type"), rs.getString("status"),
                        rs.getObject("buff_duration_rounds", Integer.class)) : null,
                skillId);
    }

    /** 消耗类型码值 → `T_CHARACTER` 的点数列名（只认职业点 / 心灵点 / 精神值三种有当前值的池）。 */
    private String pointColumn(String costType) {
        return switch (costType) {
            case POINT_PROFESSION -> "profession_point";
            case POINT_MIND -> "mind_point";
            case POINT_SPIRIT -> "spirit_point";
            case COST_TYPE_STAMINA -> "stamina_point";
            default -> throw new BizException(ErrorCode.PARAM_INVALID,
                    "技能消耗类型不是已知码值：" + costType);
        };
    }

    /** `T_CHARACTER` 的点数列名 → 双轨分流键（{@code CampaignSnapshotManager.POINT_*}）。 */
    private static String pointKindOf(String column) {
        return switch (column) {
            case "profession_point" -> com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.POINT_PROFESSION;
            case "mind_point" -> com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.POINT_MIND;
            case "spirit_point" -> com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.POINT_SPIRIT;
            case "stamina_point" -> com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.POINT_STAMINA;
            default -> throw new IllegalArgumentException("未知点数池列：" + column);
        };
    }

    /** 读一个点数池的当前值；角色卡不存在 → `40400`（数据被改坏，不是调用方的参数问题）。 */
    private Integer currentPoint(String characterId, String column) {
        List<Integer> values = jdbc.query(
                "select " + column + " from public.t_character where character_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class),
                characterId);
        if (values.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "施放者的角色卡不存在");
        }
        return values.get(0);
    }

    /** 读当前生命值（角色卡不存在 → `40400`）。 */
    private int currentHealth(String characterId) {
        List<Integer> values = jdbc.query(
                "select health_point from public.t_character where character_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class),
                characterId);
        if (values.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "施放者的角色卡不存在");
        }
        return values.get(0) == null ? 0 : values.get(0);
    }

    /**
     * 逐条扣减技能消耗（契约 §39.6）：行序 = `sort_no`；**先扣哪条都按同一规则**。
     *
     * - 资源（职业点 / 心灵点 / 精神值）：不足 → `40937`，扣后可以到 0；
     * - 生命值：**必须扣后 ≥ 1**（不足 → `40937`），不允许用技能消耗把自己扣死；
     * - 物品：按 `itemId` / `itemType` 找持有行（`HELD`、未装备、数量够），
     *   **多件可选时必须由请求指定**（`40963`），只有一件时自动选中。
     */
    private List<CharacterAbilityDtos.SkillCostResult> deductCosts(
            String characterId, String skillId, String campaignCharacterId,
            List<CharacterAbilityDtos.CostItemChoice> itemChoices) {
        boolean inCampaign = campaignCharacterId != null && !campaignCharacterId.isBlank();
        List<CostRow> rows = costRows(skillId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, String> picked = new LinkedHashMap<>();
        if (itemChoices != null) {
            for (CharacterAbilityDtos.CostItemChoice choice : itemChoices) {
                if (choice == null || blankToNull(choice.skillCostId()) == null
                        || blankToNull(choice.characterItemId()) == null) {
                    continue;
                }
                picked.put(choice.skillCostId().trim(), choice.characterItemId().trim());
            }
        }
        LocalDateTime now = LocalDateTime.now();
        List<CharacterAbilityDtos.SkillCostResult> results = new ArrayList<>(rows.size());
        for (CostRow row : rows) {
            int amount = resolveCostAmount(characterId, campaignCharacterId, row, inCampaign);
            if (amount <= 0) {
                continue;   // 脏数据：0 数量不扣也不报（保存侧已拦 1~999 / 1~100）
            }
            switch (row.costType()) {
                case "PROFESSION", "MIND", "SPIRIT", COST_TYPE_STAMINA -> {
                    String column = pointColumn(row.costType());                     // 40000
                    Integer current = inCampaign
                            ? campaignSnapshotManager.pointOf(campaignCharacterId, pointKindOf(column))
                            : currentPoint(characterId, column);
                    int before = current == null ? 0 : current;
                    if (before < amount) {
                        throw new BizException(ErrorCode.POINT_NOT_ENOUGH,
                                costLabel(row.costType()) + "不足：需要 " + amount + "，当前 " + before);
                    }
                    int after = before - amount;
                    writePoint(characterId, campaignCharacterId, column, after, now);
                    results.add(new CharacterAbilityDtos.SkillCostResult(
                            row.costType(), row.amountMode(), row.costAmount(), amount,
                            before, after, null, null, null));
                }
                case "HEALTH" -> {
                    int before = inCampaign
                            ? campaignSnapshotManager.healthOf(campaignCharacterId)
                            : currentHealth(characterId);
                    if (before <= amount) {
                        throw new BizException(ErrorCode.POINT_NOT_ENOUGH,
                                "生命值不足：需要 " + amount + "，当前 " + before
                                        + "（施放后生命值必须 ≥ 1）");
                    }
                    int after = before - amount;
                    if (inCampaign) {
                        campaignSnapshotManager.writeHealth(campaignCharacterId, after, now);
                    } else {
                        jdbc.update("update public.t_character set health_point = ?, updated_at = ?"
                                + " where character_id = ?", after, now, characterId);
                    }
                    results.add(new CharacterAbilityDtos.SkillCostResult(
                            row.costType(), row.amountMode(), row.costAmount(), amount,
                            before, after, null, null, null));
                }
                case "ITEM" -> {
                    ItemCandidate candidate = resolveItem(characterId, campaignCharacterId, row,
                            picked.get(row.skillCostId()));
                    int before = candidate.quantity();
                    consumeItem(campaignCharacterId, candidate, amount, now);
                    results.add(new CharacterAbilityDtos.SkillCostResult(
                            row.costType(), row.amountMode(), row.costAmount(), amount,
                            before, before - amount,
                            candidate.itemId(), candidate.itemName(), candidate.characterItemId()));
                }
                default -> throw new BizException(ErrorCode.PARAM_INVALID,
                        "技能消耗类型不是已知码值：" + row.costType());
            }
        }
        return results;
    }

    /** 写一个资源池（战役内走镜像双轨；角色卡侧直接写 `T_CHARACTER`）。 */
    private void writePoint(String characterId, String campaignCharacterId, String column,
                            int value, LocalDateTime now) {
        if (campaignCharacterId != null && !campaignCharacterId.isBlank()) {
            campaignSnapshotManager.writePoint(campaignCharacterId, pointKindOf(column), value, now);
        } else {
            jdbc.update("update public.t_character set " + column + " = ?, updated_at = ?"
                    + " where character_id = ?", value, now, characterId);
        }
    }

    /** 一个技能的消耗行（按 `sort_no` 升序；没有行 = 不消耗）。 */
    private List<CostRow> costRows(String skillId) {
        return jdbc.query(
                "select skill_cost_id, cost_type, cost_amount, amount_mode, item_id, item_type"
                        + " from public.t_skill_cost where skill_id = ?"
                        + " order by sort_no, skill_cost_id",
                (rs, rowNum) -> new CostRow(rs.getString("skill_cost_id"),
                        rs.getString("cost_type"), rs.getObject("cost_amount", Integer.class),
                        rs.getString("amount_mode"), rs.getString("item_id"),
                        rs.getString("item_type")),
                skillId);
    }

    /**
     * 决定这一条物品消耗扣哪一件（契约 §39.6）：
     *
     * 1. 请求指定了 `costId → characterItemId`：必须是候选之一，否则 `40000`；
     * 2. 没指定且只有一件候选：自动选它；
     * 3. 没指定且有多件候选：`40963`（行动者自行决定，由界面弹选择器后带上指定重试）。
     */
    private ItemCandidate resolveItem(String characterId, String campaignCharacterId,
                                     CostRow row, String pickedItemId) {
        int amount = row.costAmount() == null ? 0 : row.costAmount();
        List<ItemCandidate> candidates = itemCandidates(campaignCharacterId, characterId, row, amount);
        if (candidates.isEmpty()) {
            String need = row.itemId() != null
                    ? itemNameOf(row.itemId())
                    : "「" + row.itemType() + "」类型的物品";
            throw new BizException(ErrorCode.POINT_NOT_ENOUGH,
                    "物品不足：技能需要 " + amount + " 件 " + need);
        }
        if (pickedItemId != null) {
            for (ItemCandidate candidate : candidates) {
                if (pickedItemId.equals(candidate.characterItemId())) {
                    return candidate;
                }
            }
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "所选的消耗物品不可用（不属于该角色 / 数量不足 / 已装备）：" + pickedItemId);
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        StringBuilder names = new StringBuilder();
        for (ItemCandidate candidate : candidates) {
            if (names.length() > 0) {
                names.append(" / ");
            }
            names.append(candidate.itemName());
        }
        throw new BizException(ErrorCode.SKILL_COST_ITEM_REQUIRED,
                "这个技能有多件可消耗的物品，请指定消耗哪一件（costId = "
                        + row.skillCostId() + "）：" + names);
    }

    /**
     * 物品消耗的候选持有行：`HELD`、未装备、数量够、匹配 `itemId` 或 `itemType`。
     *
     * （D161）：战役内 NPC 读**物品副本**（`t_campaign_character_item_snapshot`，返回的
     * `characterItemId` 是来源持有行 id，与请求里的 id 同值）；玩家卡 / 战斗外读实际卡。
     */
    private List<ItemCandidate> itemCandidates(String campaignCharacterId, String characterId,
                                               CostRow row, int amount) {
        boolean byItem = row.itemId() != null;
        String filter = byItem ? "ci.item_id = ?" : "i.item_type = ?";
        String key = byItem ? row.itemId() : row.itemType();
        boolean mirror = campaignCharacterId != null && !campaignCharacterId.isBlank()
                && campaignSnapshotManager.hasSnapshot(campaignCharacterId);
        if (mirror) {
            return jdbc.query(
                    "select ci.source_character_item_id as character_item_id, ci.item_id, ci.quantity,"
                            + " i.item_name, i.item_type"
                            + " from public.t_campaign_character_item_snapshot ci"
                            + " join public.t_item i on i.item_id = ci.item_id"
                            + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot is null"
                            + " and coalesce(ci.quantity, 1) >= ? and " + filter
                            + " order by i.item_name, ci.source_character_item_id",
                    (rs, rowNum) -> {
                        Integer quantity = rs.getObject("quantity", Integer.class);
                        return new ItemCandidate(rs.getString("character_item_id"),
                                rs.getString("item_id"), rs.getString("item_name"),
                                rs.getString("item_type"), quantity == null ? 1 : quantity);
                    },
                    campaignCharacterId, com.flyfish.prd.item.HoldStatuses.HELD, amount, key);
        }
        return jdbc.query(
                "select ci.character_item_id, ci.item_id, ci.quantity, i.item_name, i.item_type"
                        + " from public.t_character_item ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is null"
                        + " and coalesce(ci.quantity, 1) >= ? and " + filter
                        + " order by i.item_name, ci.character_item_id",
                (rs, rowNum) -> {
                    Integer quantity = rs.getObject("quantity", Integer.class);
                    return new ItemCandidate(rs.getString("character_item_id"),
                            rs.getString("item_id"), rs.getString("item_name"),
                            rs.getString("item_type"), quantity == null ? 1 : quantity);
                },
                characterId, com.flyfish.prd.item.HoldStatuses.HELD, amount, key);
    }

    /** 扣物品：够扣就减数量，扣光则 `REMOVED` 且清空装备槽（与物品使用的移除口径一致）。 */
    private void consumeItem(String campaignCharacterId, ItemCandidate candidate, int amount,
                             LocalDateTime now) {
        int left = candidate.quantity() - amount;
        boolean mirror = campaignCharacterId != null && !campaignCharacterId.isBlank()
                && campaignSnapshotManager.hasSnapshot(campaignCharacterId);
        if (mirror) {
            // （D161）：战役内 NPC 扣**物品副本**的数量 / 状态，实际卡不动。
            if (left <= 0) {
                jdbc.update("update public.t_campaign_character_item_snapshot set quantity = 0, status = ?,"
                                + " equip_slot = null, updated_at = ?"
                                + " where campaign_character_id = ? and source_character_item_id = ?",
                        com.flyfish.prd.item.HoldStatuses.REMOVED, now, campaignCharacterId,
                        candidate.characterItemId());
            } else {
                jdbc.update("update public.t_campaign_character_item_snapshot set quantity = ?, updated_at = ?"
                                + " where campaign_character_id = ? and source_character_item_id = ?",
                        left, now, campaignCharacterId, candidate.characterItemId());
            }
            return;
        }
        if (left <= 0) {
            jdbc.update("update public.t_character_item set quantity = 0, status = ?,"
                            + " equip_slot = null, updated_at = ? where character_item_id = ?",
                    com.flyfish.prd.item.HoldStatuses.REMOVED, now, candidate.characterItemId());
        } else {
            jdbc.update("update public.t_character_item set quantity = ?, updated_at = ?"
                            + " where character_item_id = ?",
                    left, now, candidate.characterItemId());
        }
    }

    /**
     * 一条消耗行的**实际扣减数量**（契约 §107）：
     *
     * - `FIXED`：定义值原样（1~999）；
     * - `PERCENT`：按**上限**折算——`floor(上限 × 百分比 / 100)`，**至少 1**；
     *   上限走双轨（NPC 读副本、玩家读实际卡），与扣减本身同一口径。
     */
    private int resolveCostAmount(String characterId, String campaignCharacterId, CostRow row,
                                  boolean inCampaign) {
        int raw = row.costAmount() == null ? 0 : row.costAmount();
        if (!COST_MODE_PERCENT.equals(row.amountMode())) {
            return raw;
        }
        if (!COST_TYPE_HEALTH.equals(row.costType()) && !"SPIRIT".equals(row.costType())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有生命值 / 精神值允许按上限比例消耗，当前类型 " + row.costType());
        }
        String capColumn = COST_TYPE_HEALTH.equals(row.costType())
                ? "max_health_point" : "max_spirit_point";
        int max = inCampaign
                ? (COST_TYPE_HEALTH.equals(row.costType())
                        ? nz(campaignSnapshotManager.maxHealthOf(campaignCharacterId))
                        : nz(campaignSnapshotManager.maxSpiritOf(campaignCharacterId)))
                : nz(currentPoint(characterId, capColumn));
        return Math.max(1, (int) Math.floor(max * raw / 100.0));
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    /** 物品名（给「物品不足」的提示用；物品被外力删除时回落成 id）。 */
    private String itemNameOf(String itemId) {
        List<String> names = jdbc.query(
                "select item_name from public.t_item where item_id = ?",
                (rs, rowNum) -> rs.getString(1), itemId);
        return names.isEmpty() || names.get(0) == null ? itemId : names.get(0);
    }

    /** 消耗类型的中文名（只用于提示文案）。 */
    private static String costLabel(String costType) {
        return switch (costType) {
            case "HEALTH" -> "生命值";
            case "SPIRIT" -> "精神值";
            case POINT_PROFESSION -> "职业点";
            case POINT_MIND -> "心灵点";
            case COST_TYPE_STAMINA -> "体力点";
            case "ITEM" -> "物品";
            default -> costType;
        };
    }

    /** 可施放效果行：SQL 里就把 owner / 启用 / CHAR_ATTR 白名单判掉，顺序按 `attr_code` 确定。 */
    private List<SkillEffect> effectRows(String skillId) {
        List<Object> args = new ArrayList<>();
        args.add("SKILL");
        args.add(skillId);
        args.add(SkillStatuses.ENABLED);
        String placeholders = String.join(",", CHAR_ATTR_CODES.stream().map(code -> "?").toList());
        args.addAll(CHAR_ATTR_CODES);
        return jdbc.query(
                "select attr_code, num_value from public.t_attr_value"
                        + " where owner_type = ? and owner_id = ? and status = ?"
                        + " and attr_code in (" + placeholders + ")"
                        + " order by attr_code",
                (rs, rowNum) -> new SkillEffect(
                        rs.getString("attr_code"), toInt(rs.getBigDecimal("num_value"))),
                args.toArray());
    }

    private static int toInt(BigDecimal value) {
        return value == null ? 0 : value.intValue();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** 技能定义里施放要用的五列（消耗改读 `T_SKILL_COST`，不在本行）。 */
    private record SkillRow(String skillId, String skillName, String skillType, String status,
                            Integer buffDurationRounds) {
    }

    /** 一条消耗行（`T_SKILL_COST`）。 */
    private record CostRow(String skillCostId, String costType, Integer costAmount,
                           String amountMode, String itemId, String itemType) {
    }

    /** 一件可消耗的持有行（物品消耗的候选）。 */
    private record ItemCandidate(String characterItemId, String itemId, String itemName,
                                 String itemType, Integer quantity) {
    }
}
