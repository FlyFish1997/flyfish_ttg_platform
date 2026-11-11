package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色成长（批次 84 起：**经验只累积、升级由人点**；契约 §81 / 业务规则 §37）。
 *
 * <p>本类是**实际卡侧**（`T_CHARACTER`）成长规则的唯一实现；NPC 的战役副本侧由
 * {@code campaignsnapshot/CampaignSnapshotManager} 逐行镜像同一套口径（落副本表，实际卡一字不动）。
 * 两个「经验到账」入口（战斗结算 {@code BattleService#settleExperience} 与手动补发
 * {@code CampaignCharacterService#adjustExp}）仍然只调 {@link #applyExperience}，本类只做规则，
 * 不判权限、不写操作日志——那是调用方的事。
 *
 * # 经验到账：只累加（批次 84 改口径）
 *
 * {@link #applyExperience} 只写 `exp` / `profession_exp`：`level` / `profession_level` **不变**、
 * `levelsGained` / `professionLevelsGained` 回执恒 `0`、**不再重算上限**、不发放属性点。
 * 到账入口与「两轨同值累加 / 无职业不拿职业经验 / amount = 0 无事发生」的旧口径保持不变。
 * 旧口径「经验到账即自动升级、可连升多级」（业务规则 §4.1 2026-10-24 条）**已废止**。
 *
 * # 手动升级（{@link #levelUp}）
 *
 * - **角色轨**：从 L 升 L+1 需**累计经验** {@code 50 × L × (L + 1)}（= `Σ(N=1..L) 100N`，与旧算法同一公式）；
 *   `exp ≥ 累计门槛` → 可升，点一次 **+1 级**。
 * - **职业轨**：`profession_id` 非空、该职业有启用曲线行、`profession_exp ≥ 累计门槛` → 可升，点一次 +1 级；
 *   **无职业 / 曲线为空 → 该轨永远不可升**（不是错误）。
 * - **一次点击 = 每条轨各自 +1（各自达标时）**：两轨独立、互不否决；**经验不扣减**。
 * - **属性点发放**：**角色轨每升 1 级 → 未分配属性点 +5**；职业轨升级不发点。
 * - **升级副作用**：升级时按业务规则 §4.2 / 契约 §89 重算上限
 *   （生命 / 精神两列按 `CharacterCapService` 的唯一公式重算、`max_stamina_point = 等级 × 2 + 敏捷`），
 *   **当前值一律不动**、不涨属性、不同步自带天赋 / 技能、不回满资源点。
 * - 两轨都不可升 → {@link ErrorCode#LEVEL_UP_NOT_AVAILABLE}（40958），**一个字段都不写**。
 *
 * # 属性点加点（{@link #allocateAttributes}）
 *
 * 五项增量（每项可空 = 0，给了必须 ≥ 1、至少一项；由 {@code CharacterGrowthService} 解析校验）：
 * 1. 五项基础属性必须全部已初始化，否则 {@code 40000}；
 * 2. 加后任一项 `> 等级 × 10`（等级 NULL 按 0）→ {@code 40000}（业务规则 §19.3：超限一律 40000、不新增错误码）；
 * 3. 增量合计 `> attr_point` → {@link ErrorCode#ATTRIBUTE_POINT_NOT_ENOUGH}（40959）。
 * 通过后：五项 += 增量、`attr_point -= 合计`、重算生命 / 精神两列上限
 * （`CharacterCapService` 唯一公式；当前值不变）。**只增不减**。
 *
 * # 行动点上限（批次 86，契约 §83 / 业务规则 §39）
 *
 * 当前行动点只存「当前值」两列（实际卡 / 战役副本），**上限是推导值**：
 * `floor(等级 / 10) + floor(职业等级 / 10) + 1`（等级 NULL 按 **0**、职业等级 NULL / 无职业按 0）。
 * 唯一实现在 {@link #actionPointCapOf(Integer, Integer)}，实际卡视图 / `/board` /
 * 建卡初始化 / 拉卡镜像 / 启用 / 每战役回合回满共用。**本批不实现消耗、不拦截任何动作、
 * 不加错误码**（用户拍板「先把字段加上去，怎么消耗之后会再定」）。
 *
 * # 历史空值怎么读（全项目一条读法）
 *
 * `level` / `profession_level` 为 `NULL` 时按 **0** 起算（批次 95 / 契约 §88.2 第 3 条，
 * 原按 1）；`attr_point` 为 `NULL` 按 **0** 读。判定里的负等级同样按 0 兜底。
 */
@Service
public class CharacterProgressService {

    /**
     * 角色轨：等级未填时按 **0** 读（批次 95 / 契约 §88.2 第 3 条，原按 1）。
     *
     * <p>于是 `attrCapOf(null) = 0`、`roleExpToNextLevel(null) = 0`、
     * `actionPointCapOf(null, …) = 1`（0 / 10 + 0 + 1）；职业等级同一条读法。
     */
    private static final int DEFAULT_LEVEL = 0;

    /** 角色轨阈值系数：从 N 升 N+1 需 `100 × N`（契约 §45.2 第 1 条）。 */
    private static final int ROLE_LEVEL_EXP_STEP = 100;

    /** 属性上限 = 等级 × 10（业务规则 §4.2；只约束基础五项属性）。 */
    private static final int ATTR_CAP_PER_LEVEL = 10;

    /** 角色轨每升 1 级发放的未分配属性点（批次 84，用户拍板：每级 5 点）。 */
    private static final int ATTR_POINTS_PER_LEVEL = 5;

    /** 字典 {@code ENABLE_STATUS} 的「启用」：曲线只认启用行。 */
    private static final String STATUS_ENABLED = "ENABLED";

    private final CharacterRepository characterRepository;
    private final JdbcTemplate jdbc;
    /**
     * 生命 / 精神上限公式的唯一实现（批次 96，契约 §89.2 第 3 行）：升级与加点都是公式输入变化，
     * 必须重算两列。公式不在这里重写。
     */
    private final CharacterCapService capService;

    public CharacterProgressService(CharacterRepository characterRepository, JdbcTemplate jdbc,
                                    CharacterCapService capService) {
        this.characterRepository = characterRepository;
        this.jdbc = jdbc;
        this.capService = capService;
    }

    // ==================== 经验到账（只累加，不再升级） ====================

    /**
     * 经验到账：**只累加经验**、两轨等级不变、不重算上限（批次 84，契约 §81.1；同一事务，
     * 事务边界由调用方决定）。
     *
     * @param characterId 角色卡 id（不存在 → `40400`，属数据被改坏）
     * @param amount      本次经验增量；`0` = 无事发生，**负数不是合法输入**（调用方必须先校验）
     */
    @Transactional
    public ProgressResult applyExperience(String characterId, int amount) {
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "角色卡不存在");
        }
        if (amount < 0) {
            throw new IllegalArgumentException("经验增量不能为负（调用方必须先校验）");
        }
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "角色卡不存在"));

        int expBefore = nonNull(character.getExp());
        int levelBefore = levelOf(character.getLevel());
        String professionId = blankToNull(character.getProfessionId());
        Integer professionLevelBefore = professionId == null ? null : levelOf(character.getProfessionLevel());

        if (amount == 0) {
            // 契约 §81.1：amount = 0 不写任何字段（连 updated_at 都不碰）
            return new ProgressResult(expBefore, expBefore, levelBefore, levelBefore, 0,
                    professionLevelBefore,
                    professionId == null ? null : character.getProfessionLevel(),
                    professionId == null ? null : Integer.valueOf(0));
        }

        int expAfter = (int) Math.min(Integer.MAX_VALUE, (long) expBefore + amount);
        character.setExp(expAfter);
        // 职业轨：无职业 → profession_exp 一个字段都不动；有职业 → 与角色经验同值累加。
        if (professionId != null) {
            int professionExpBefore = nonNull(character.getProfessionExp());
            character.setProfessionExp(
                    (int) Math.min(Integer.MAX_VALUE, (long) professionExpBefore + amount));
        }
        // 批次 84：等级不动（NULL 也不写）、不重算上限、不发放属性点。
        character.setUpdatedAt(LocalDateTime.now());
        characterRepository.save(character);

        return new ProgressResult(expBefore, expAfter, levelBefore, levelBefore, 0,
                professionLevelBefore,
                professionId == null ? null : character.getProfessionLevel(),
                professionId == null ? null : Integer.valueOf(0));
    }

    // ==================== 手动升级（实际卡侧） ====================

    /**
     * 手动升级（实际卡侧，契约 §81.1）：每条**达门槛的轨各 +1 级**；角色轨升级发 5 点未分配属性点；
     * 两轨都不可升 → `40958`，一个字段都不写。
     *
     * <p>调用方（{@code CharacterGrowthService}）已经完成权限判定与「玩家卡 / NPC 副本」分流；
     * 本方法只做规则与落库。
     */
    @Transactional
    public CharacterGrowthModels.Change levelUp(String characterId) {
        CharacterEntity character = requireCharacter(characterId);
        CharacterGrowthModels.State before = stateOf(character);

        boolean roleAvailable = roleLevelUpAvailable(character.getExp(), character.getLevel());
        String professionId = blankToNull(character.getProfessionId());
        Integer professionLevel = professionId == null ? null : levelOf(character.getProfessionLevel());
        boolean professionAvailable = professionId != null
                && professionLevelUpAvailable(professionId, professionLevel, character.getProfessionExp());
        if (!roleAvailable && !professionAvailable) {
            throw new BizException(ErrorCode.LEVEL_UP_NOT_AVAILABLE);
        }

        LocalDateTime now = LocalDateTime.now();
        if (roleAvailable) {
            int levelAfter = before.level() + 1;
            character.setLevel(levelAfter);
            character.setAttrPoint(nonNull(character.getAttrPoint()) + ATTR_POINTS_PER_LEVEL);
            character.setMaxStaminaPoint(levelAfter * 2 + nonNull(character.getAgility()));
        }
        if (professionAvailable) {
            character.setProfessionLevel(professionLevel + 1);
        }
        // 批次 96（契约 §89.2 第 3 行）：等级 / 职业等级都是上限公式的输入 → 重算两列。
        // 当前值一律不动（§89.2：上限变化不补满、不夹取）。
        if (roleAvailable || professionAvailable) {
            capService.recomputeFor(character);
        }
        character.setUpdatedAt(now);
        characterRepository.save(character);
        return new CharacterGrowthModels.Change(before, stateOf(character));
    }

    // ==================== 属性点加点（实际卡侧） ====================

    /**
     * 属性点加点（实际卡侧，契约 §81.1 / §2.3 校验顺序）：五项属性未初始化 → `40000`；
     * 加后超「等级 × 10」→ `40000`；点数不足 → `40959`。通过后属性 += 增量、点数 -= 合计、
     * 重算三项上限（当前值不变）。
     *
     * @param deltas 五项增量（调用方已校验：每项可空，非空 ≥ 1 的整数、至少一项）
     */
    @Transactional
    public CharacterGrowthModels.Change allocateAttributes(String characterId,
                                                           CharacterGrowthModels.AttributeDeltas deltas) {
        if (deltas == null || deltas.isEmpty()) {
            throw new IllegalArgumentException("属性增量必须至少一项（调用方必须先校验）");
        }
        CharacterEntity character = requireCharacter(characterId);
        requireAttributesInitialized(character.getStrength(), character.getConstitution(),
                character.getSpirit(), character.getAgility(), character.getCharm());

        CharacterGrowthModels.State before = stateOf(character);
        int attrCap = attrCapOf(character.getLevel());
        int strengthAfter = addDelta(character.getStrength(), deltas.strength(), "力量", attrCap);
        int constitutionAfter = addDelta(character.getConstitution(), deltas.constitution(), "体质", attrCap);
        int spiritAfter = addDelta(character.getSpirit(), deltas.spirit(), "精神", attrCap);
        int agilityAfter = addDelta(character.getAgility(), deltas.agility(), "敏捷", attrCap);
        int charmAfter = addDelta(character.getCharm(), deltas.charm(), "魅力", attrCap);

        long total = deltas.total();
        if (total > before.attrPoint()) {
            throw new BizException(ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH,
                    "未分配属性点不足：本次合计 " + total + " 点，当前只有 " + before.attrPoint() + " 点");
        }

        character.setStrength(strengthAfter);
        character.setConstitution(constitutionAfter);
        character.setSpirit(spiritAfter);
        character.setAgility(agilityAfter);
        character.setCharm(charmAfter);
        character.setAttrPoint(before.attrPoint() - (int) total);
        // 批次 96（契约 §89.2 第 3 行）：属性是上限公式的输入 → 重算生命 / 精神两列上限。
        // 当前值一律不动（业务规则 §4.2 / §37 R3；§89.2：上限变化不补满、不夹取）。
        capService.recomputeFor(character);
        character.setMaxStaminaPoint(before.level() * 2 + agilityAfter);
        character.setUpdatedAt(LocalDateTime.now());
        characterRepository.save(character);
        return new CharacterGrowthModels.Change(before, stateOf(character));
    }

    // ==================== 视图 / 判定用的派生口径（唯一实现） ====================

    /**
     * 角色轨「从当前等级升下一级所需」= `100 × 等级(按 0 读)`（契约 §45.3 / §81.4；
     * 与 {@code NpcCharacterView} 的 `expToNextLevel` 同式，本批 `/board` 也用它）。
     */
    public int roleExpToNextLevel(Integer level) {
        int levelValue = levelOf(level);
        if (levelValue > Integer.MAX_VALUE / ROLE_LEVEL_EXP_STEP) {
            return Integer.MAX_VALUE;
        }
        return levelValue * ROLE_LEVEL_EXP_STEP;
    }

    /** 属性上限 = `等级(按 0 读) × 10`（业务规则 §4.2；五项基础属性共用）。 */
    public int attrCapOf(Integer level) {
        int levelValue = levelOf(level);
        if (levelValue > Integer.MAX_VALUE / ATTR_CAP_PER_LEVEL) {
            return Integer.MAX_VALUE;
        }
        return levelValue * ATTR_CAP_PER_LEVEL;
    }

    /**
     * **行动点上限（唯一公式实现）**（批次 86，契约 §83.2 / 业务规则 §39）：
     * `floor(等级 / 10) + floor(职业等级 / 10) + 1`。
     *
     * <p>读法与全项目一致：`level` 为 `NULL` 按 **0**（批次 95 / 契约 §88.2 第 3 条，原按 1）、
     * `professionLevel` 为 `NULL` 按 **0**（无职业时调用方传 `null`，见下面那个重载）；
     * 整数除法即向下取整，结果**恒 ≥ 1**。等级不设上限，但结果收敛到 {@link Integer#MAX_VALUE}
     * （公式本身不会溢出：两项都还是 int，商之和 + 1 仍 < 2^31；这里用 long 只是把「收敛」写成显式行为）。
     *
     * <p>三个消费点共用它：实际卡视图（{@code NpcCharacterView}）、`/board`（生效卡面）、
     * 每战役回合推进 / 拉卡 / 启用的回满写入。**任何地方都不许再写第二份行动点上限公式。**
     */
    public int actionPointCapOf(Integer level, Integer professionLevel) {
        long levelValue = levelOf(level);
        long professionValue = professionLevel == null ? 0L : Math.max(0L, professionLevel);
        long cap = levelValue / 10L + professionValue / 10L + 1L;
        return (int) Math.min(Integer.MAX_VALUE, cap);
    }

    /**
     * 同上，外加「**无职业 → 职业项按 0**」（契约 §83.2 第 2 条）：`professionId` 为空 / 空白时
     * 无论库里 `profession_level` 有没有历史脏值，职业项都不计入。
     */
    public int actionPointCapOf(Integer level, String professionId, Integer professionLevel) {
        return actionPointCapOf(level, blankToNull(professionId) == null ? null : professionLevel);
    }

    /**
     * 角色轨**现在可升**：`exp ≥ 累计门槛`（`exp` 为 NULL 按 0 读；等级 NULL 按 0 读）。
     *
     * <p>⚠️ 已知边界（批次 95 / §88.2 第 3 条的字面结果，**有意保留、未加 `level > 0` 兜底**）：
     * 等级按 0 读时累计门槛 `50 × 0 × 1 = 0`，所以「未填等级」的卡在 `exp ≥ 0` 时判定为**可升**
     * （0 → 1 级只是补上「未初始化」这一级，且 1 级本身不需要经验）。若日后决定关闭这个入口，
     * 必须**同时**改本方法与副本侧 `CampaignSnapshotManager#levelUp` 的内联门槛，否则实际卡 /
     * 战役副本会分叉；`/board` 的派生布尔调用本方法，会自动跟随。
     */
    public boolean roleLevelUpAvailable(Integer exp, Integer level) {
        return nonNull(exp) >= cumulativeRoleExpToNextLevel(levelOf(level));
    }

    /**
     * 职业轨「从当前职业等级升下一级所需」（视图派生字段，契约 §45.3 / §81.4）：
     * 无职业 / 该职业**没有任何启用行** → `null`；其余取「`profession_level ≤ 当前等级`的最大行」，
     * 当前等级低于最小行或高于最大行时都按**最后一行**（「表外沿用最大行」）。
     */
    public Integer professionExpToNextLevel(String professionId, Integer professionLevel) {
        String id = blankToNull(professionId);
        if (id == null) {
            return null;
        }
        List<CurveRow> curve = curveOf(id);
        if (curve.isEmpty()) {
            return null;
        }
        return costToNextLevel(curve, levelOf(professionLevel));
    }

    /** 兼容既有调用方：读一张实际卡的职业曲线派生字段。 */
    @Transactional(readOnly = true)
    public Integer professionExpToNextLevel(CharacterEntity character) {
        if (character == null) {
            return null;
        }
        return professionExpToNextLevel(character.getProfessionId(), character.getProfessionLevel());
    }

    /**
     * 职业轨**现在可升**：有职业 + 曲线非空 + `profession_exp ≥ 累计门槛`。
     * 曲线为空 / 无职业 → `false`（不是错误，只是不可点）。
     *
     * <p>⚠️ 已知边界（同 {@link #roleLevelUpAvailable}）：职业等级按 0 读时累计门槛为 0，
     * 所以「有职业但职业等级未初始化」的卡（建卡常态）在 `profession_exp ≥ 0` 时判定为可升，
     * 第一次点击是 0 → 1。这是 §88.2 第 3 条的字面口径；若日后要关闭，同样必须与实际卡 /
     * 副本侧两处实现同步改，不能只改这里。
     */
    public boolean professionLevelUpAvailable(String professionId, Integer professionLevel,
                                             Integer professionExp) {
        String id = blankToNull(professionId);
        if (id == null) {
            return false;
        }
        List<CurveRow> curve = curveOf(id);
        if (curve.isEmpty()) {
            return false;
        }
        int level = levelOf(professionLevel);
        if (costToNextLevel(curve, level) == null) {
            return false;   // 曲线在某一级断了：永远升不上去
        }
        return nonNull(professionExp) >= cumulativeProfessionExpToNextLevel(curve, level);
    }

    // ==================== 内部：状态 / 校验 / 升级公式 ====================

    private CharacterEntity requireCharacter(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "角色卡不存在");
        }
        return characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "角色卡不存在"));
    }

    /**
     * 一张实际卡的成长字段快照（回执 / 日志的前后值都从这里取）。
     * `professionLevel` 无职业时为 `null`（回执「无职业三项 null」靠它区分）。
     */
    private static CharacterGrowthModels.State stateOf(CharacterEntity character) {
        String professionId = blankToNull(character.getProfessionId());
        return new CharacterGrowthModels.State(
                levelOf(character.getLevel()),
                professionId == null ? null : levelOf(character.getProfessionLevel()),
                character.getExp(),
                character.getProfessionExp(),
                nonNull(character.getAttrPoint()),
                character.getStrength(), character.getConstitution(), character.getSpirit(),
                character.getAgility(), character.getCharm(),
                character.getMaxHealthPoint(), character.getMaxSpiritPoint(),
                character.getMaxStaminaPoint());
    }

    /**
     * 五项基础属性必须全部已初始化（批次 84，契约 §81.1）：建卡没给数值的卡不能加点 →
     * `40000`（「未初始化」与「填了 0」是两回事）。
     */
    private static void requireAttributesInitialized(Integer strength, Integer constitution,
                                                     Integer spirit, Integer agility, Integer charm) {
        if (strength == null || constitution == null || spirit == null
                || agility == null || charm == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该角色卡没有数值，不能加点");
        }
    }

    /**
     * 加一项增量并做**上限**拦截（业务规则 §19.3：写基础属性超限一律 `40000`，不新增错误码）：
     * `加后 > 等级 × 10` → `40000`，message 点名上限与当前值。
     *
     * <p>Q-05 的「初始值不受上限约束」仍然有效：某属性本来就高于上限时，任何加点都会超限 →
     * 拒绝（不加），而不是把既有值拉回来。
     */
    private static int addDelta(Integer current, Integer delta, String label, int attrCap) {
        int base = current == null ? 0 : current;
        int deltaValue = delta == null ? 0 : delta;
        int after = base + deltaValue;
        if (after > attrCap) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "属性超过上限（等级 × 10 = " + attrCap + "）：" + label + " " + after + " > " + attrCap);
        }
        return after;
    }

    /** 读某职业的启用曲线（按等级升序；等级为空的行没有意义，直接过滤掉）。 */
    private List<CurveRow> curveOf(String professionId) {
        return jdbc.query(
                "select profession_level, required_exp from public.t_profession_level_exp"
                        + " where profession_id = ? and status = ? and profession_level is not null"
                        + " order by profession_level",
                (rs, rowNum) -> new CurveRow(
                        rs.getInt("profession_level"),
                        rs.getObject("required_exp", Integer.class)),
                professionId, STATUS_ENABLED);
    }

    /**
     * 「升到 {@code level + 1} 级所需的**累计经验**」（角色轨）：
     * `Σ(N=1..level) 100N = 50 × level × (level + 1)`。
     *
     * 等级极大时乘积会溢出 long——此时返回 {@link Long#MAX_VALUE}，
     * 效果是「这个等级再也升不上去」，而不是把门槛算成负数后死循环。
     */
    private long cumulativeRoleExpToNextLevel(int level) {
        try {
            return Math.multiplyExact(Math.multiplyExact(50L, level), (long) level + 1);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    /** 「升到 {@code level + 1} 级所需的累计经验」（职业轨）：逐行累加 1..level 的 `required_exp`。 */
    private long cumulativeProfessionExpToNextLevel(List<CurveRow> curve, int level) {
        long total = 0;
        for (int current = 1; current <= level; current++) {
            Integer cost = costToNextLevel(curve, current);
            if (cost == null) {
                return Long.MAX_VALUE;   // 曲线在某一级断了：等价于「无法再升」
            }
            total += cost;
        }
        return total;
    }

    /**
     * 「从 {@code level} 升到下一级」所需经验（曲线表口径，契约 §45.5 ③）：
     * 取 `profession_level ≤ level` 的最大行；没有（level 低于最小行）→ 最后一行。
     * 值缺失 / 非正 → `null`（无法继续升级——防止累计门槛恒 0 的死循环）。
     */
    private Integer costToNextLevel(List<CurveRow> curve, int level) {
        Integer cost = null;
        for (CurveRow row : curve) {
            if (row.level() <= level) {
                cost = row.requiredExp();
            } else {
                break;
            }
        }
        if (cost == null) {
            cost = curve.get(curve.size() - 1).requiredExp();
        }
        return cost != null && cost > 0 ? cost : null;
    }

    private static int levelOf(Integer level) {
        return level == null ? DEFAULT_LEVEL : Math.max(DEFAULT_LEVEL, level);
    }

    private static int nonNull(Integer value) {
        return value == null ? 0 : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 一次到账的完整结果（两轨的前后值与升级级数）。批次 84 起等级不再变化，
     * `levelsGained` / `professionLevelsGained` 恒 `0`；无职业时职业三项为 `null`。
     */
    public record ProgressResult(
            int expBefore,
            int expAfter,
            int levelBefore,
            int levelAfter,
            int levelsGained,
            Integer professionLevelBefore,
            Integer professionLevelAfter,
            Integer professionLevelsGained) {
    }

    /** 曲线表的一行（只取判定要用的两列）。 */
    private record CurveRow(int level, Integer requiredExp) {
    }
}
