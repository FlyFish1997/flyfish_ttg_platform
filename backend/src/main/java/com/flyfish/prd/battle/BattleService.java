package com.flyfish.prd.battle;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 战斗模块（契约 §16，规则正本 `业务规则契约.md` §3.5，用户 2026-10-12 逐字口径）。
 *
 * # 六个"最容易做错的地方"在这里怎么落地
 *
 * 1. **掷骰可复现**：骰值是 `(本场战斗的 random_seed, 第几次掷骰)` 的**纯函数**
 *    （{@link BattleDice}），序号来自**已落库的 `hit_roll` 条数**。所以「重放同一串请求」与
 *    「对账历史骰值」都不依赖进程内状态；
 * 2. **本批恒为 0 的修正**：天赋 / 武器 / 物品修正与技能基础伤害统一从
 *    {@link BattleModifiers#ZERO} 进来（§16.2 第 5 步），算式里留着位置；
 * 3. **格子加成真的被读**：出手方格读 `HIT` / `DAMAGE`、目标格读 `DODGE` / `DAMAGE_REDUCTION`
 *    （`T_ATTR_VALUE`，`owner_type` = `MAP_CELL` 或 `MAP_BUILDING_CELL`，校验第 36 条）——
 *    有落位物化格用落位格，否则用地图底色格；
 * 4. **不可战斗按战役记**：生命值归零写 `T_CAMPAIGN_CHARACTER.combat_status = UNFIGHTABLE`，
 *    **不动 `T_CHARACTER.status`**、**不新增阵亡 / 退役码值**（决策 34）；
 * 5. **体力不会被扣成负数**：不足直接 `40915`，先判后写（校验第 27 条）。
 *    **体力读写只有一份实现**——`position/CharacterStaminaStore`（Lead 裁定 Q2）：
 *    `NULL = 未初始化 → 视为满值`（上限 = 等级 × 2 + 敏捷，`level` NULL 视为 1、`agility` NULL 视为 0），
 *    扣减时把当前值与上限一起落库，所以本类**一行体力 SQL 都没有**；
 * 6. **跨界引用拦在查询条件里**：参战者查询一律带 `battle_id` 条件、角色卡查询一律判
 *    「属于本战役且在用」，所以"拿别场战斗的参战者 / 别场战役的卡"根本查不出来 → `40413` / `40400`。
 *
 * # 权限（契约 §16.1 + §16.5 的逐端点表）
 *
 * - **写** = 该战役的店家（含管理员）；玩家账号在 Controller 上就被 `40300` 挡掉；
 * - **读** = 该战役的店家 ∪ **在团成员**（沿用 §14.1 的战役可见性）；
 * - 判定分三类：**不可见 → `40412`**（不承认它存在）、**是店家但不是这个战役的店家 → `40302`**、
 *   **角色不允许 → `40300`**。§16.5 的逐端点表把 `40302` 明确写成「店家但不是这个战役的」，
 *   本类照该表实现（与战役端点的 `40411` 读法不同，已在完成报告里点名）。
 *
 * # 刻意不发明的东西
 *
 * - **不判胜负**（Q-71）、**不做参战者中途退出**（Q-72）、**不提供恢复可战斗的端点**（Q-73）、
 *   **不做增益**（Q-70）；
 * - **战斗移动不重复建筑内外判定**（§12.4 的 `40909`–`40911`）：契约给 `actions` 的错误码表里
 *   没有它们，本批只做「越界 / 不可通行 / 同格占位 / 体力」（§16.2 的字段表逐条）。
 */
@Service
public class BattleService {

    /** 固定命中值（§3.3 逐字：命中 = **10** + 各修正）。 */
    private static final int BASE_HIT_VALUE = 10;

    /**
     * `level` 为 NULL 时的等级口径 = **1**（Lead 裁定：全队只留一条读法）。
     * 体力那半由 {@code CharacterStaminaStore} 按同一口径算，本类只用于职业点上限。
     */
    private static final int DEFAULT_LEVEL = 1;

    /** 格子加成：`T_ATTR_VALUE.attr_code`（字典 `MAP_ATTR`）。 */
    private static final String ATTR_HIT = "HIT";
    private static final String ATTR_DAMAGE = "DAMAGE";
    private static final String ATTR_DODGE = "DODGE";
    private static final String ATTR_DAMAGE_REDUCTION = "DAMAGE_REDUCTION";

    /** 格子加成主体：地图底色格 / 落位物化格（字典 `ATTR_OWNER_TYPE`）。 */
    private static final String OWNER_MAP_CELL = "MAP_CELL";
    private static final String OWNER_MAP_BUILDING_CELL = "MAP_BUILDING_CELL";

    /** 字典 `CAMPAIGN_CHARACTER_STATUS` 的「在用」。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";
    /** 字典 `CAMPAIGN_MEMBER_STATUS` 的「在团」。 */
    private static final String MEMBER_ACTIVE = "ACTIVE";
    /** 字典 `SKILL_HOLD_STATUS` 的「已装配」。 */
    private static final String SKILL_EQUIPPED = "EQUIPPED";
    /** 字典 `POSITION_STATUS` 的「在图中」。 */
    private static final String POSITION_ON_MAP = "ON_MAP";
    /** 字典 `MAP_BUILDING_STATUS` 的「生效落位」= 完好 ∪ 已摧毁。 */
    private static final List<String> ACTIVE_PLACEMENT_STATUSES = List.of("INTACT", "DESTROYED");

    private final BattleRepository battleRepository;
    private final BattleParticipantRepository participantRepository;
    private final BattleActionRepository actionRepository;
    private final JdbcTemplate jdbc;
    /**
     * **体力的唯一实现**（Lead 裁定 Q2）：本类不写任何体力 SQL，只调它的
     * `of` / `deduct` / `refill`；口诀是「NULL = 未初始化 → 视为满值」。
     */
    private final CharacterStaminaStore staminaStore;

    public BattleService(BattleRepository battleRepository,
                         BattleParticipantRepository participantRepository,
                         BattleActionRepository actionRepository,
                         JdbcTemplate jdbc,
                         CharacterStaminaStore staminaStore) {
        this.battleRepository = battleRepository;
        this.participantRepository = participantRepository;
        this.actionRepository = actionRepository;
        this.jdbc = jdbc;
        this.staminaStore = staminaStore;
    }

    // ==================== 建战斗 / 查战斗 ====================

    /**
     * 建一场战斗：`mapId` 必须是**该战役所用剧本**下章节的地图（否则 `40407`）；
     * `randomSeed` 可选，不传由服务端生成，**两种都落库**（§16.3）。
     */
    @Transactional
    public BattleDtos.BattleView create(String campaignId, String viewerId, BattleDtos.CreateBattleRequest request) {
        CampaignRef campaign = requireCampaign(campaignId);              // 40411
        requireCampaignWritable(campaign, viewerId);                     // 40302（别的店家）
        Integer randomSeed = resolveSeed(request.randomSeed());          // 40000
        requireMapOfScenario(request.mapId(), campaign.scenarioId());    // 40407

        LocalDateTime now = LocalDateTime.now();
        BattleEntity battle = new BattleEntity();
        battle.setBattleId(UserService.newId());
        battle.setCampaignId(campaignId);
        battle.setMapId(request.mapId());
        battle.setStatus(BattleStatuses.ONGOING);
        battle.setRoundNo(1);
        battle.setRandomSeed(randomSeed);
        battle.setStartedAt(now);
        battle.setCreatedAt(now);
        battle.setUpdatedAt(now);
        battleRepository.save(battle);
        return BattleDtos.BattleView.of(battle);
    }

    /** 该战役的战斗列表（店家或在团成员可见）。 */
    @Transactional(readOnly = true)
    public List<BattleDtos.BattleView> listOfCampaign(String campaignId, String viewerId) {
        CampaignRef campaign = requireCampaign(campaignId);              // 40411
        requireCampaignReadable(campaign, viewerId);                     // 40302 / 40411
        return battleRepository.findByCampaignIdOrderByCreatedAtDesc(campaignId).stream()
                .map(BattleDtos.BattleView::of)
                .toList();
    }

    /** 详情 = 战斗 + 参战者（含先手顺序）。 */
    @Transactional(readOnly = true)
    public BattleDtos.BattleDetailView detail(String battleId, String viewerId) {
        BattleEntity battle = requireBattleReadable(battleId, viewerId);   // 40412 / 40302
        return BattleDtos.BattleDetailView.of(battle, participantViews(battleId));
    }

    // ==================== 参战者 ====================

    /**
     * 加参战者：`campaignCharacterId` 必须是**本战役**里**在用**的角色卡
     * ——不存在 / 不属于这个战役 / 不是「在用」都是 `40400`；重复加 → `40918`（校验第 38 条）。
     *
     * 顺带**回满体力点**：「进入战斗时回满」（§16.2 第 6 步）的唯一落点就是这里
     * ——参战者加入的那一刻就是他"进入战斗"。
     */
    @Transactional
    public BattleDtos.BattleParticipantView addParticipant(String battleId, String viewerId,
                                                            BattleDtos.AddParticipantRequest request) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        String campaignCharacterId = request.campaignCharacterId();
        CampaignCharacterRef campaignCharacter = findCampaignCharacter(campaignCharacterId);
        if (campaignCharacter == null
                || !battle.getCampaignId().equals(campaignCharacter.campaignId())
                || !CAMPAIGN_CHARACTER_ACTIVE.equals(campaignCharacter.status())) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    "战役角色卡不存在 / 不属于这个战役 / 不是「在用」，不能参战");
        }
        if (participantRepository.existsByBattleIdAndCampaignCharacterId(battleId, campaignCharacterId)) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_EXISTS);
        }

        LocalDateTime now = LocalDateTime.now();
        BattleParticipantEntity participant = new BattleParticipantEntity();
        participant.setParticipantId(UserService.newId());
        participant.setBattleId(battleId);
        participant.setCampaignCharacterId(campaignCharacterId);
        participant.setCreatedAt(now);
        participant.setUpdatedAt(now);
        try {
            participantRepository.saveAndFlush(participant);
        } catch (DataIntegrityViolationException ex) {
            // 并发下"先查后插"可能双双通过：唯一约束 uq_t_battle_participant 才是最终防线
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_EXISTS);
        }

        // 「进入战斗时回满」：体力读写走唯一实现 CharacterStaminaStore（Lead 裁定 Q2）
        staminaStore.refill(campaignCharacter.characterId());
        return participantViews(battleId).stream()
                .filter(view -> campaignCharacterId.equals(view.campaignCharacterId()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL, "参战者刚写入却查不到"));
    }

    // ==================== 先手 ====================

    /**
     * 结算先手顺序（§3.2）：
     *
     * 1. 先看**天赋 / 技能 / 物品 / 增益 / 特殊情况**里有没有「必然先手」——**本批恒不成立**
     *    （那五个来源的模块都没做），所以**恒走第 2 步**；
     * 2. 否则按 `agility` → `strength` → `constitution` → `charm` → `spirit` **逐项比较，大者优先**；
     * 3. 五项全同 → 按加入时间、再按 `participant_id` 定序（**确定性**：同一批参战者与属性
     *    必定得到同一个顺序，重算可重放）。
     *
     * **可以重复调用**：重算并覆盖 `initiative_order`，不报错（契约 §16.1 的契约推定）；
     * 战斗已结束 → `40917`。
     */
    @Transactional
    public List<BattleDtos.BattleParticipantView> resolveInitiative(String battleId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        List<InitiativeRow> rows = initiativeRows(battleId);
        rows.sort(Comparator
                // 第 1 步：必然先手（0 在前）。本批恒 false，所以这一步恒不改变次序。
                .comparingInt((InitiativeRow row) -> hasGuaranteedInitiative(
                        row.campaignCharacterId(), row.characterId()) ? 0 : 1)
                // 第 2 步：五项属性逐项比较，数值大者优先
                .thenComparing(Comparator.comparingInt(InitiativeRow::agility).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::strength).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::constitution).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::charm).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::spirit).reversed())
                // 全同的兜底：确定性，不靠数据库返回顺序
                .thenComparing(row -> row.createdAt() == null ? LocalDateTime.MIN : row.createdAt())
                .thenComparing(InitiativeRow::participantId));

        Map<String, BattleParticipantEntity> byParticipantId = new HashMap<>();
        for (BattleParticipantEntity entity : participantRepository.findByBattleIdOrderByCreatedAtAsc(battleId)) {
            byParticipantId.put(entity.getParticipantId(), entity);
        }
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < rows.size(); i++) {
            BattleParticipantEntity entity = byParticipantId.get(rows.get(i).participantId());
            if (entity != null) {
                entity.setInitiativeOrder(i + 1);
                entity.setUpdatedAt(now);
            }
        }
        // 顺序由 JPA 脏检查落库，而下面的视图装配走的是 JDBC 直读**同一个事务**——
        // 不先 flush，读回来的仍是旧值（`initiative_order` 会显示成 null）。
        participantRepository.flush();
        return participantViews(battleId);
    }

    // ==================== 行动 ====================

    /** 执行一次行动：移动 或 技能伤害（§16.2）。 */
    @Transactional
    public BattleDtos.BattleActionView execute(String battleId, String viewerId,
                                               BattleDtos.BattleActionRequest request) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        String actionType = request.actionType() == null ? "" : request.actionType().trim();
        if (BattleActionTypes.MOVE.equals(actionType)) {
            ParticipantRef actor = requireParticipant(battleId, request.actorCampaignCharacterId());  // 40413
            requireFightable(actor);                                                                  // 40916
            return move(battle, actor, request);
        }
        if (BattleActionTypes.SKILL_DAMAGE.equals(actionType)) {
            ParticipantRef actor = requireParticipant(battleId, request.actorCampaignCharacterId());  // 40413
            requireFightable(actor);                                                                  // 40916
            return skillDamage(battle, actor, request);
        }
        // WEAPON_DAMAGE 本批不产出；其余码值也不收（§16.2 字段表 / §16.5 → 40000）
        throw new BizException(ErrorCode.PARAM_INVALID,
                "actionType 只接受 MOVE / SKILL_DAMAGE（WEAPON_DAMAGE 本批不产出），收到 " + request.actionType());
    }

    /** 战斗中移动：越界 `40003` → 不可通行 `40009` → 同格占位 `40913` → 体力 `40915`。 */
    private BattleDtos.BattleActionView move(BattleEntity battle, ParticipantRef actor,
                                             BattleDtos.BattleActionRequest request) {
        Integer toRowNo = request.toRowNo();
        Integer toColNo = request.toColNo();
        if (toRowNo == null || toColNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "MOVE 必须给 toRowNo / toColNo");
        }

        MapRef map = requireMap(battle.getMapId());                        // 40407
        if (toRowNo < 0 || toRowNo >= map.rowCount() || toColNo < 0 || toColNo >= map.colCount()) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + toRowNo + "," + toColNo + ") 超出地图范围 "
                            + map.rowCount() + "×" + map.colCount());       // 40003
        }
        CellRef targetCell = mapCell(battle.getMapId(), toRowNo, toColNo);
        if (targetCell == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标格不在这张图的网格里");
        }
        if (targetCell.passable() != 1) {
            throw new BizException(ErrorCode.TARGET_CELL_NOT_PASSABLE,
                    "目标格 (" + toRowNo + "," + toColNo + ") 不可通行");   // 40009
        }

        PositionRef from = positionOf(actor.characterId(), battle.getMapId());
        if (from == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "行动者在这张战斗地图上没有「在图中」的位置记录，无法结算移动");
        }
        if (occupiedByOther(battle.getMapId(), toRowNo, toColNo, actor.characterId())) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                    "(" + toRowNo + "," + toColNo + ") 已经有别的角色了");   // 40913
        }

        // 角色卡必须存在（否则 40400）；体力够不够不在这里判——那是 CharacterStaminaStore 的事
        requireStats(actor.characterId());
        int staminaCost = targetCell.moveCost();
        if (!staminaStore.deduct(actor.characterId(), staminaCost)) {
            // 先判后写：体力**不会被扣成负数**（§16.6 的钉子 / 校验第 27 条）。
            // 体力读写的唯一实现在 position/CharacterStaminaStore（Lead 裁定 Q2），本类不再写体力 SQL。
            throw new BizException(ErrorCode.STAMINA_NOT_ENOUGH,
                    "体力点不足：进入这一格需要 " + staminaCost + " 点");   // 40915
        }

        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?, updated_at = ?"
                        + " where character_id = ? and map_id = ?",
                toRowNo, toColNo, now, actor.characterId(), battle.getMapId());

        BattleActionEntity action = newAction(battle, BattleActionTypes.MOVE, actor, now);
        action.setFromRowNo(from.rowNo());
        action.setFromColNo(from.colNo());
        action.setToRowNo(toRowNo);
        action.setToColNo(toColNo);
        action.setStaminaCost(staminaCost);
        actionRepository.save(action);
        return BattleDtos.BattleActionView.of(action);
    }

    /**
     * 技能伤害（§16.2 第 1–4 步）：
     *
     * 1. 命中值 = 10 + 敏捷修正 + 力量修正 + 魅力修正 − 目标敏捷修正 + 出手方格 `HIT` − 目标格 `DODGE`；
     * 2. 掷 1d20（本场种子）→ `hitRoll ≤ hitValue` 即命中；
     * 3. 命中才算伤害 = 技能基础伤害(0) + 天赋修正(0) + 武器修正(0) + 力量修正 + 精神修正
     *    − 目标体质修正 − 目标魅力修正 − 目标减伤(0) + 出手方格 `DAMAGE` − 目标格 `DAMAGE_REDUCTION`；
     * 4. 写 `healthBefore` / `healthAfter`；归零 ⇒ 目标在本战役进入「不可战斗」。
     *
     * **未命中 → 伤害相关字段全 `null`、不扣生命**（§16.2 第 3 步）。
     */
    private BattleDtos.BattleActionView skillDamage(BattleEntity battle, ParticipantRef actor,
                                                    BattleDtos.BattleActionRequest request) {
        String targetCampaignCharacterId = request.targetCampaignCharacterId();
        if (targetCampaignCharacterId == null || targetCampaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "SKILL_DAMAGE 必须给 targetCampaignCharacterId");
        }
        ParticipantRef target = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);   // 40413
        String skillId = request.skillId();
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "SKILL_DAMAGE 必须给 skillId");
        }
        requireEquippedSkill(actor.characterId(), skillId);                                          // 40400

        // 本批恒为 0 的修正项统一从这里进来（接口留位）
        BattleModifiers modifiers = BattleModifiers.ZERO;
        CharacterStats attacker = requireStats(actor.characterId());
        CharacterStats defender = requireStats(target.characterId());
        CellBonus attackerCell = cellBonus(actor.characterId(), battle.getMapId());
        CellBonus defenderCell = cellBonus(target.characterId(), battle.getMapId());

        // ---- 第 1 步：命中值 ----
        int hitValue = BASE_HIT_VALUE
                + attacker.agility() + attacker.strength() + attacker.charm()      // 敏捷 / 力量 / 魅力修正
                - defender.agility()                                              // 目标敏捷修正（躲避）
                + attackerCell.hit() - defenderCell.dodge();                      // 格子加成

        // ---- 第 2 步：掷 1d20（可复现）----
        int seed = battle.getRandomSeed() == null ? 0 : battle.getRandomSeed();
        int rollIndex = (int) actionRepository.countByBattleIdAndHitRollIsNotNull(battle.getBattleId()) + 1;
        int hitRoll = BattleDice.roll(seed, rollIndex);
        boolean hit = hitRoll <= hitValue;

        LocalDateTime now = LocalDateTime.now();
        BattleActionEntity action = newAction(battle, BattleActionTypes.SKILL_DAMAGE, actor, now);
        action.setTargetParticipantId(target.participantId());
        action.setSkillId(skillId);
        action.setHitValue(hitValue);
        action.setHitRoll(hitRoll);
        action.setIsHit(hit ? 1 : 0);

        if (hit) {
            // ---- 第 3 步：伤害 ----
            int damageValue = modifiers.skillBaseDamage()          // 技能情况（技能自身基础伤害，本批 0）
                    + modifiers.talentModifier()                   // 天赋修正（本批 0）
                    + modifiers.weaponModifier()                   // 武器修正（本批 0）
                    + attacker.strength() + attacker.spirit()      // 力量修正 + 精神修正
                    - defender.constitution() - defender.charm()   // 目标体质 / 魅力修正
                    - modifiers.targetDamageReduction()            // 目标减伤（本批 0）
                    + attackerCell.damage() - defenderCell.damageReduction();

            // ---- 第 4 步：扣血与不可战斗 ----
            int healthBefore = defender.healthPoint() == null ? 0 : defender.healthPoint();
            int healthAfter = healthBefore - damageValue;
            jdbc.update("update public.t_character set health_point = ?, updated_at = ? where character_id = ?",
                    healthAfter, now, target.characterId());
            if (healthAfter <= 0) {
                // 「不可战斗」按**战役**记：只动 T_CAMPAIGN_CHARACTER.combat_status，
                // 不动 T_CHARACTER.status，也没有阵亡 / 退役码值（决策 34）
                jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                                + " where campaign_character_id = ?",
                        CombatStatuses.UNFIGHTABLE, now, target.campaignCharacterId());
            }
            action.setDamageValue(damageValue);
            action.setHealthBefore(healthBefore);
            action.setHealthAfter(healthAfter);
        }

        actionRepository.save(action);
        return BattleDtos.BattleActionView.of(action);
    }

    // ==================== 回合 / 结束 ====================

    /**
     * 进入下一回合：`round_no + 1`，并在**回合边界回满**全体参战者的**体力点**与**职业点**。
     *
     * 上限公式（开工清单 §3.5 逐字，后三项本批取 0）：
     * 体力点上限 = `等级 × 2 + 敏捷修正 + 天赋修正 + 物品修正`（**由 `CharacterStaminaStore` 实现**）；
     * 职业点上限 = `等级 × 10 + 天赋修正 + 物品修正`（职业点不是体力，仍在本类算）。
     * **心灵点不回满**（§3.5：店家手动发放、不回满）。
     */
    @Transactional
    public BattleDtos.BattleView nextRound(String battleId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        LocalDateTime now = LocalDateTime.now();
        battle.setRoundNo((battle.getRoundNo() == null ? 1 : battle.getRoundNo()) + 1);
        battle.setUpdatedAt(now);
        for (ParticipantRef participant : participantsOf(battleId)) {
            // 体力：唯一实现（Lead 裁定 Q2）
            staminaStore.refill(participant.characterId());
            // 职业点：不归体力仓管，仍按 §3.5 的上限公式写
            CharacterStats stats = statsOf(participant.characterId());
            if (stats != null) {
                jdbc.update("update public.t_character set profession_point = ?, updated_at = ?"
                        + " where character_id = ?", professionCap(stats), now, participant.characterId());
            }
        }
        return BattleDtos.BattleView.of(battle);
    }

    /** 结束战斗：`status → FINISHED`、写 `ended_at`；**不判胜负**（Q-71）。已结束 → `40917`。 */
    @Transactional
    public BattleDtos.BattleView finish(String battleId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917
        LocalDateTime now = LocalDateTime.now();
        battle.setStatus(BattleStatuses.FINISHED);
        battle.setEndedAt(now);
        battle.setUpdatedAt(now);
        return BattleDtos.BattleView.of(battle);
    }

    // ==================== 先手：第 1 步的查询口 ====================

    /**
     * 先手第 1 步：**天赋 / 技能 / 物品 / 增益 / 特殊情况**里有没有「必然先手」。
     *
     * 本批那五个来源一个都没做（增益连定义都没有，Q-70），所以恒返回 `false`
     * ——**先手恒走第 2 步**（开工清单 §3.2 + §3.5 表格）。参数与分支留位。
     */
    private boolean hasGuaranteedInitiative(String campaignCharacterId, String characterId) {
        if (!BattleModifiers.GUARANTEED_INITIATIVE_SOURCE_AVAILABLE) {
            return false;
        }
        return hasDeclaredGuaranteedInitiative(campaignCharacterId, characterId);
    }

    /** 留给天赋 / 技能 / 物品 / 增益模块接上后实现；本批无来源，恒 `false`。 */
    private boolean hasDeclaredGuaranteedInitiative(String campaignCharacterId, String characterId) {
        return false;
    }

    // ==================== 权限与校验 ====================

    private void requireOngoing(BattleEntity battle) {
        if (BattleStatuses.FINISHED.equals(battle.getStatus())) {
            throw new BizException(ErrorCode.BATTLE_ENDED);   // 40917
        }
    }

    /** 战斗写权限：本战役的店家 / 管理员；别的店家 → `40302`；不可见 → `40412`。 */
    private BattleEntity requireBattleWritable(String battleId, String viewerId) {
        BattleEntity battle = requireBattle(battleId);                       // 40412
        CampaignRef campaign = requireCampaign(battle.getCampaignId());      // 40412
        if (campaign.shopId().equals(viewerId)) {
            return battle;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能操作自己开的战役下的战斗");   // 40302
        }
        throw new BizException(ErrorCode.BATTLE_NOT_FOUND);                  // 40412
    }

    /** 战斗读权限：本战役的店家 ∪ 在团成员；别的店家 → `40302`；不可见 → `40412`。 */
    private BattleEntity requireBattleReadable(String battleId, String viewerId) {
        BattleEntity battle = requireBattle(battleId);                       // 40412
        CampaignRef campaign = requireCampaign(battle.getCampaignId());      // 40412
        if (campaign.shopId().equals(viewerId) || isActiveMember(campaign.campaignId(), viewerId)) {
            return battle;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能看自己开的战役下的战斗");     // 40302
        }
        throw new BizException(ErrorCode.BATTLE_NOT_FOUND);                  // 40412
    }

    /** 战役写权限（建战斗走这条）：别的店家 → `40302`。 */
    private void requireCampaignWritable(CampaignRef campaign, String viewerId) {
        if (campaign.shopId().equals(viewerId)) {
            return;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能在自己开的战役下开战斗");      // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                // 40411
    }

    /** 战役读权限（战斗列表走这条）：店家 ∪ 在团成员；别的店家 → `40302`；其余 → `40411`。 */
    private void requireCampaignReadable(CampaignRef campaign, String viewerId) {
        if (campaign.shopId().equals(viewerId) || isActiveMember(campaign.campaignId(), viewerId)) {
            return;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能看自己开的战役下的战斗");      // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                // 40411
    }

    /** 参战者必须在这场战斗的名单里（带 `battle_id` 条件查 → 别场战斗的参战者查不出来）。 */
    private ParticipantRef requireParticipant(String battleId, String campaignCharacterId) {
        ParticipantRef participant = findParticipant(battleId, campaignCharacterId);
        if (participant == null) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);   // 40413
        }
        return participant;
    }

    private void requireFightable(ParticipantRef participant) {
        if (CombatStatuses.UNFIGHTABLE.equals(participant.combatStatus())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FIGHTABLE);        // 40916
        }
    }

    /** 技能必须真实存在、且是该角色**已装配**的技能（校验 `SKILL_HOLD_STATUS = EQUIPPED`）→ 否则 `40400`。 */
    private void requireEquippedSkill(String characterId, String skillId) {
        Integer exists = jdbc.queryForObject(
                "select count(*) from public.t_skill where skill_id = ?", Integer.class, skillId);
        if (exists == null || exists == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "技能不存在");
        }
        Integer equipped = jdbc.queryForObject(
                "select count(*) from public.t_character_skill"
                        + " where character_id = ? and skill_id = ? and status = ?",
                Integer.class, characterId, skillId, SKILL_EQUIPPED);
        if (equipped == null || equipped == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "这个技能不是该角色已装配的技能");
        }
    }

    /** 战斗的图必须存在，且是**该战役所用剧本**下章节的地图 → 否则 `40407`。 */
    private MapRef requireMapOfScenario(String mapId, String scenarioId) {
        MapRef map = findMap(mapId);
        if (map == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND);
        }
        Integer chapters = jdbc.queryForObject(
                "select count(*) from public.t_chapter where chapter_id = ? and scenario_id = ?",
                Integer.class, map.chapterId(), scenarioId);
        if (chapters == null || chapters == 0) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "这张地图不属于该战役所用的剧本");
        }
        return map;
    }

    /** 战斗自己的图（结算移动 / 加成时用）；不存在即数据被外力改坏。 */
    private MapRef requireMap(String mapId) {
        MapRef map = findMap(mapId);
        if (map == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "战斗所用的地图不存在");
        }
        return map;
    }

    private CampaignRef requireCampaign(String campaignId) {
        CampaignRef campaign = jdbc.query(
                "select campaign_id, shop_id, scenario_id from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? new CampaignRef(
                        rs.getString("campaign_id"), rs.getString("shop_id"), rs.getString("scenario_id")) : null,
                campaignId);
        if (campaign == null) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);   // 40411
        }
        return campaign;
    }

    private BattleEntity requireBattle(String battleId) {
        return battleRepository.findById(battleId)
                .orElseThrow(() -> new BizException(ErrorCode.BATTLE_NOT_FOUND));   // 40412
    }

    // ==================== 取值（跨模块只读） ====================

    /**
     * 参战者 + 它的战役角色卡 + 角色卡（`combat_status` 从战役角色卡取，见决策 34）。
     * 缺失的战役角色卡行不会让查询失败：`combat_status` 为 `null` 时按"可战斗"处理。
     */
    private ParticipantRef findParticipant(String battleId, String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select p.participant_id, p.campaign_character_id, cc.character_id, cc.combat_status"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " where p.battle_id = ? and p.campaign_character_id = ?",
                rs -> rs.next() ? new ParticipantRef(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getString("combat_status")) : null,
                battleId, campaignCharacterId);
    }

    private CampaignCharacterRef findCampaignCharacter(String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select campaign_character_id, campaign_id, character_id, status, combat_status"
                        + " from public.t_campaign_character where campaign_character_id = ?",
                rs -> rs.next() ? new CampaignCharacterRef(
                        rs.getString("campaign_character_id"), rs.getString("campaign_id"),
                        rs.getString("character_id"), rs.getString("status"),
                        rs.getString("combat_status")) : null,
                campaignCharacterId);
    }

    /**
     * 角色卡的**公式输入列**。
     *
     * **体力不在这里**：它的读写在 {@code position/CharacterStaminaStore}（唯一实现，Lead 裁定 Q2），
     * 所以这个 record 既不读 `stamina_point` 也不读 `max_stamina_point`——同一个人体力从哪来只有一处。
     */
    private CharacterStats statsOf(String characterId) {
        if (characterId == null) {
            return null;
        }
        return jdbc.query(
                "select level, strength, constitution, spirit, agility, charm, health_point"
                        + " from public.t_character where character_id = ?",
                rs -> rs.next() ? new CharacterStats(
                        rs.getObject("level", Integer.class), nz(rs, "strength"), nz(rs, "constitution"),
                        nz(rs, "spirit"), nz(rs, "agility"), nz(rs, "charm"),
                        rs.getObject("health_point", Integer.class)) : null,
                characterId);
    }

    /** 角色卡缺失属于数据被改坏：`40400`（通用"资源不存在"）。 */
    private CharacterStats requireStats(String characterId) {
        CharacterStats stats = statsOf(characterId);
        if (stats == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "参战者的角色卡不存在");
        }
        return stats;
    }

    private MapRef findMap(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select map_id, chapter_id, row_count, col_count from public.t_map where map_id = ?",
                rs -> rs.next() ? new MapRef(
                        rs.getString("map_id"), rs.getString("chapter_id"),
                        nz(rs, "row_count"), nz(rs, "col_count")) : null,
                mapId);
    }

    private CellRef mapCell(String mapId, int rowNo, int colNo) {
        return jdbc.query(
                "select map_cell_id, passable, move_cost from public.t_map_cell"
                        + " where map_id = ? and row_no = ? and col_no = ?",
                rs -> rs.next() ? new CellRef(
                        rs.getString("map_cell_id"), nz(rs, "passable"), nz(rs, "move_cost")) : null,
                mapId, rowNo, colNo);
    }

    private PositionRef positionOf(String characterId, String mapId) {
        return jdbc.query(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = ?",
                rs -> rs.next() ? new PositionRef(nz(rs, "row_no"), nz(rs, "col_no")) : null,
                characterId, mapId, POSITION_ON_MAP);
    }

    /** 同一张图上、同一个坐标、在图中、且**不是自己**的位置行 → 同格占位（40913）。 */
    private boolean occupiedByOther(String mapId, int rowNo, int colNo, String characterId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character_position"
                        + " where map_id = ? and row_no = ? and col_no = ? and status = ? and character_id <> ?",
                Integer.class, mapId, rowNo, colNo, POSITION_ON_MAP, characterId);
        return count != null && count > 0;
    }

    private List<ParticipantRef> participantsOf(String battleId) {
        return jdbc.query(
                "select p.participant_id, p.campaign_character_id, cc.character_id, cc.combat_status"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " where p.battle_id = ?",
                (rs, rowNum) -> new ParticipantRef(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getString("combat_status")),
                battleId);
    }

    private boolean isActiveMember(String campaignId, String userId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_member"
                        + " where campaign_id = ? and user_id = ? and status = ?",
                Integer.class, campaignId, userId, MEMBER_ACTIVE);
        return count != null && count > 0;
    }

    private boolean isShopOrAdmin(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.stream().anyMatch(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type));
    }

    // ==================== 格子加成（校验第 36 条） ====================

    /**
     * 读角色**所在格**的加成：出手方格用 `HIT` / `DAMAGE`、目标格用 `DODGE` / `DAMAGE_REDUCTION`。
     *
     * **分层取法**（跨表决策 29 / 规则 §3.4 的注）：这一格有**生效落位**的物化格就用它
     * （`owner_type = MAP_BUILDING_CELL`），否则用地图底色格（`MAP_CELL`）——
     * 于是"建筑被摧毁 / 撤下后露出原地形"这条不会因为结算读错源而失效。
     *
     * 角色在这张图上**没有位置**时不报错、按无加成处理：攻击本身不要求双方都已落位。
     */
    private CellBonus cellBonus(String characterId, String mapId) {
        PositionRef position = positionOf(characterId, mapId);
        if (position == null) {
            return CellBonus.NONE;
        }
        String ownerType = OWNER_MAP_CELL;
        String ownerId;
        String buildingCellId = activePlacementCellIdAt(mapId, position.rowNo(), position.colNo());
        if (buildingCellId != null) {
            ownerType = OWNER_MAP_BUILDING_CELL;
            ownerId = buildingCellId;
        } else {
            CellRef cell = mapCell(mapId, position.rowNo(), position.colNo());
            if (cell == null) {
                return CellBonus.NONE;
            }
            ownerId = cell.mapCellId();
        }
        return new CellBonus(
                attrValue(ownerType, ownerId, ATTR_HIT),
                attrValue(ownerType, ownerId, ATTR_DAMAGE),
                attrValue(ownerType, ownerId, ATTR_DODGE),
                attrValue(ownerType, ownerId, ATTR_DAMAGE_REDUCTION));
    }

    /** 这一格上**生效落位**（完好 ∪ 已摧毁）的物化格 id；没有则 `null`（用地图底色格）。 */
    private String activePlacementCellIdAt(String mapId, int rowNo, int colNo) {
        List<String> cells = jdbc.query(
                "select c.map_building_cell_id from public.t_map_building_cell c"
                        + " join public.t_map_building b on b.map_building_id = c.map_building_id"
                        + " where b.map_id = ? and c.row_no = ? and c.col_no = ?"
                        + "   and b.status in (?, ?)"
                        + " order by c.map_building_cell_id",
                (rs, rowNum) -> rs.getString("map_building_cell_id"),
                mapId, rowNo, colNo, ACTIVE_PLACEMENT_STATUSES.get(0), ACTIVE_PLACEMENT_STATUSES.get(1));
        return cells.isEmpty() ? null : cells.get(0);
    }

    /** 一条启用中的属性值；没有就是 0（`num_value` 的小数部分直接截断——本批没有小数的口径）。 */
    private int attrValue(String ownerType, String ownerId, String attrCode) {
        BigDecimal value = jdbc.query(
                "select num_value from public.t_attr_value"
                        + " where owner_type = ? and owner_id = ? and attr_code = ? and status = ?",
                rs -> rs.next() ? rs.getBigDecimal("num_value") : null,
                ownerType, ownerId, attrCode, "ENABLED");
        return value == null ? 0 : value.intValue();
    }

    // ==================== 回合边界回满 ====================
    //
    // 体力那半**不在这里**：唯一实现在 position/CharacterStaminaStore（of / deduct / refill，
    // Lead 裁定 Q2）。本类只保留**职业点**这一项——它不是体力，不归那个仓管。

    /**
     * 职业点上限 = `等级 × 10 + 天赋修正(0) + 物品修正(0)`（§3.5）；下限 0。
     *
     * **`level` 为 NULL 一律视为 1**（Lead 裁定：全队只留一条读法，与体力一致）。
     * 所以这里读的是**可空**的 {@code CharacterStats.level}——"等级没初始化（NULL）"与
     * "等级真的是 0"是两回事，折成同一个 int 就再也分不开了。
     */
    private int professionCap(CharacterStats stats) {
        int level = stats.level() == null ? DEFAULT_LEVEL : stats.level();
        return Math.max(0, level * 10
                + BattleModifiers.ZERO.talentModifier() + BattleModifiers.ZERO.itemModifier());
    }

    // ==================== 装配 ====================

    /**
     * 参战者视图：`characterName` 从 `T_CHARACTER` 取、`combatStatus` 从
     * `T_CAMPAIGN_CHARACTER.combat_status` 取（都是**派生**，前端不许多请求一次自己 join）。
     */
    private List<BattleDtos.BattleParticipantView> participantViews(String battleId) {
        return jdbc.query(
                "select p.participant_id, p.battle_id, p.campaign_character_id, p.initiative_order, p.created_at,"
                        + " c.character_name, cc.combat_status"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ?"
                        + " order by case when p.initiative_order is null then 1 else 0 end,"
                        + "   p.initiative_order, p.created_at, p.participant_id",
                (rs, rowNum) -> new BattleDtos.BattleParticipantView(
                        rs.getString("participant_id"), rs.getString("battle_id"),
                        rs.getString("campaign_character_id"), rs.getString("character_name"),
                        rs.getString("combat_status"),
                        rs.getObject("initiative_order", Integer.class),
                        rs.getObject("created_at", LocalDateTime.class)),
                battleId);
    }

    private List<InitiativeRow> initiativeRows(String battleId) {
        return jdbc.query(
                "select p.participant_id, p.campaign_character_id, p.created_at, cc.character_id,"
                        + " coalesce(c.agility, 0) as agility, coalesce(c.strength, 0) as strength,"
                        + " coalesce(c.constitution, 0) as constitution, coalesce(c.charm, 0) as charm,"
                        + " coalesce(c.spirit, 0) as spirit"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ?",
                (rs, rowNum) -> new InitiativeRow(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getInt("agility"), rs.getInt("strength"), rs.getInt("constitution"),
                        rs.getInt("charm"), rs.getInt("spirit")),
                battleId);
    }

    private BattleActionEntity newAction(BattleEntity battle, String actionType,
                                         ParticipantRef actor, LocalDateTime now) {
        BattleActionEntity action = new BattleActionEntity();
        action.setActionId(UserService.newId());
        action.setBattleId(battle.getBattleId());
        action.setRoundNo(battle.getRoundNo() == null ? 1 : battle.getRoundNo());
        action.setActionType(actionType);
        action.setActorParticipantId(actor.participantId());
        action.setCreatedAt(now);
        action.setUpdatedAt(now);
        return action;
    }

    /** 列可能为空（建卡时数值列恒为空）→ 按 0 参与计算。 */
    private static int nz(java.sql.ResultSet rs, String column) {
        try {
            return rs.getInt(column);
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("读取列 " + column + " 失败", ex);
        }
    }

    // ==================== 内部取值对象 ====================

    private record CampaignRef(String campaignId, String shopId, String scenarioId) {
    }

    private record CampaignCharacterRef(String campaignCharacterId, String campaignId, String characterId,
                                        String status, String combatStatus) {
    }

    private record ParticipantRef(String participantId, String campaignCharacterId, String characterId,
                                  String combatStatus) {
    }

    private record MapRef(String mapId, String chapterId, int rowCount, int colCount) {
    }

    private record CellRef(String mapCellId, int passable, int moveCost) {
    }

    private record PositionRef(int rowNo, int colNo) {
    }

    /**
     * 角色的公式输入。`level` **可空**：NULL = 没初始化（按 {@link #DEFAULT_LEVEL} 读成 1），
     * 0 = 真的是 0 级——两者不能折成同一个 int。
     */
    private record CharacterStats(Integer level, int strength, int constitution, int spirit, int agility, int charm,
                                  Integer healthPoint) {
    }

    /** 先手比较用：参与者的身份 + 五项属性（角色卡缺失时属性按 0）。 */
    private record InitiativeRow(String participantId, String campaignCharacterId, String characterId,
                                 LocalDateTime createdAt, int agility, int strength, int constitution,
                                 int charm, int spirit) {
    }

    /** 一格的四项加成；没有就是全 0。 */
    private record CellBonus(int hit, int damage, int dodge, int damageReduction) {

        static final CellBonus NONE = new CellBonus(0, 0, 0, 0);
    }

    // ==================== 随机种子 ====================

    /**
     * `randomSeed` 可选：不传由服务端生成；**不是整数 → `40000`**（§16.5）。
     *
     * 声明成 `Object` 才能亲手判类型（见 {@code BattleDtos.CreateBattleRequest} 的注释）。
     */
    private Integer resolveSeed(Object raw) {
        if (raw == null) {
            return ThreadLocalRandom.current().nextInt();
        }
        if (raw instanceof Integer value) {
            return value;
        }
        if (raw instanceof Long value) {
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, "randomSeed 超出整型范围");
            }
            return value.intValue();
        }
        if (raw instanceof Short value) {
            return value.intValue();
        }
        if (raw instanceof Byte value) {
            return value.intValue();
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "randomSeed 必须是整数");
    }
}
