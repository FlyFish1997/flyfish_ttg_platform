package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色成长（批次 38 / D65，契约 §45.2）：**经验到账 → 两轨升级 → 只重算上限**的**唯一实现点**。
 *
 * 为什么必须只有一处：两个到账入口（战斗结算 {@code BattleService#settleExperience} 与手动补发
 * {@code CampaignCharacterService#adjustExp}）如果各写一份升级逻辑，迟早会出现「战斗里能连升、手动补发
 * 只升一级」这种两份真源。本类只做规则，不判权限、不写操作日志——那是调用方的事。
 *
 * # 两轨规则（契约 §45.2 第 1–5 条）
 *
 * - **角色轨**：从 N 升 N+1 需 {@code 100 × N}；判定用**累计经验**（升到 L 级的总门槛 =
 *   {@code Σ(N=1..L-1) 100N}），**不扣经验**、可连升；等级不设上限。
 * - **职业轨**：{@code profession_id} 为空 → 不加职业经验、不升；非空 → 本次 {@code amount}
 *   **与角色轨同值**加进 {@code profession_exp}。曲线来自 {@code T_PROFESSION_LEVEL_EXP}
 *   （`profession_id` + `profession_level`，**只读启用行**）：第 N 行是「N → N+1 所需」，
 *   累计判定、可连升；**等级超出表内最大行 → 沿用最大行的 `required_exp` 继续**；
 *   **没有任何启用行 → 职业轨不升**（经验照常累加，不报错）。
 * - **升级副作用（只有一件）**：按业务规则契约 §4.2 重算三个上限——
 *   `max_health_point = 体质`、`max_spirit_point = 精神`、
 *   `max_stamina_point = 等级 × 2 + 敏捷`（修正项仍 0）；**当前值一律不动**、
 *   不涨属性、不同步自带清单、不回满（§45.5 效力边界 ②）。
 *
 * # 历史空值怎么读（全项目一条读法）
 *
 * `level` / `profession_level` 为 `NULL` 时按 **1** 起算（与 `BattleService.DEFAULT_LEVEL`、
 * `CharacterStaminaStore`、「等级未填按 1 读」同一口径）。职业轨的 NULL 只在**真的升了**之后才落库，
 * 所以「曲线表为空 → 职业轨不升」不会被写成「职业等级莫名变成 1」。
 *
 * # `amount = 0` 是合法的「无事发生」
 *
 * 战斗结算的等级差修正可能把经验压到 0（契约 §38.7 的 `max(0, 基数 + 修正)`）。这时**只返回原值、
 * 一个字段都不写**：契约 §45.2 明确「`amount = 0` 不产生升级，也不写「升 0 级」噪声」。
 * 手动补发入口已经要求 `amount > 0`（§45.6），所以 0 只可能来自战斗。
 */
@Service
public class CharacterProgressService {

    /** 角色轨：等级未填时按 1 读（全项目一条读法）。 */
    private static final int DEFAULT_LEVEL = 1;

    /** 角色轨阈值系数：从 N 升 N+1 需 `100 × N`（契约 §45.2 第 1 条）。 */
    private static final int ROLE_LEVEL_EXP_STEP = 100;

    /** 字典 {@code ENABLE_STATUS} 的「启用」：曲线只认启用行。 */
    private static final String STATUS_ENABLED = "ENABLED";

    private final CharacterRepository characterRepository;
    private final JdbcTemplate jdbc;

    public CharacterProgressService(CharacterRepository characterRepository, JdbcTemplate jdbc) {
        this.characterRepository = characterRepository;
        this.jdbc = jdbc;
    }

    /**
     * 经验到账：累加经验、两轨连升、升级时重算上限（**同一事务**，事务边界由调用方决定）。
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
            // 契约 §45.2：amount = 0 不产生升级、不写噪声——连 updated_at 都不碰
            return new ProgressResult(expBefore, expBefore, levelBefore, levelBefore, 0,
                    professionLevelBefore,
                    professionId == null ? null : character.getProfessionLevel(),
                    professionId == null ? null : Integer.valueOf(0));
        }

        // ---- 角色轨：累计经验 ≥ 累计门槛就升级，可连升（不设上限、不扣经验）----
        int expAfter = (int) Math.min(Integer.MAX_VALUE, (long) expBefore + amount);
        int levelAfter = levelBefore;
        // 门槛是**累计值**（不是「本级再要多少」）：exp 是累计经验，所以直接和「升到下一级所需累计经验」比。
        long roleThreshold = cumulativeRoleExpToNextLevel(levelAfter);
        while (expAfter >= roleThreshold) {
            levelAfter++;
            roleThreshold = cumulativeRoleExpToNextLevel(levelAfter);
        }
        character.setExp(expAfter);
        character.setLevel(levelAfter);

        // ---- 职业轨：无职业 → 职业经验 / 职业等级一个字段都不动（契约 §45.2 第 2 条）----
        Integer professionLevelAfter;
        Integer professionLevelsGained;
        if (professionId == null) {
            professionLevelAfter = null;
            professionLevelsGained = null;
        } else {
            int professionExpBefore = nonNull(character.getProfessionExp());
            int professionExpAfter = (int) Math.min(Integer.MAX_VALUE, (long) professionExpBefore + amount);
            character.setProfessionExp(professionExpAfter);

            List<CurveRow> curve = curveOf(professionId);
            int computed = professionLevelBefore;   // NULL 已按 1 读
            if (!curve.isEmpty()) {
                // 门槛同样是**累计值**：升到 L+1 级所需的经验 = Σ(1..L) 的逐级 required_exp
                Integer cost = costToNextLevel(curve, computed);
                long professionThreshold = cost == null
                        ? Long.MAX_VALUE : cumulativeProfessionExpToNextLevel(curve, computed);
                while (cost != null && professionExpAfter >= professionThreshold) {
                    computed++;
                    cost = costToNextLevel(curve, computed);
                    if (cost != null) {
                        professionThreshold += cost;
                    }
                }
                if (computed > professionLevelBefore) {
                    character.setProfessionLevel(computed);
                }
            }
            if (computed > professionLevelBefore) {
                professionLevelAfter = computed;
                professionLevelsGained = computed - professionLevelBefore;
            } else {
                // 曲线为空 / 没升：等级保持原样（历史 NULL 不会被写成 1）
                professionLevelAfter = character.getProfessionLevel();
                professionLevelsGained = 0;
            }
        }

        int levelsGained = levelAfter - levelBefore;
        if (levelsGained > 0) {
            // 升级副作用只有这一件：重算上限（修正项 0）；当前值全部保持原样（契约 §45.2 / §4.2）
            character.setMaxHealthPoint(character.getConstitution());
            character.setMaxSpiritPoint(character.getSpirit());
            int agility = character.getAgility() == null ? 0 : character.getAgility();
            character.setMaxStaminaPoint(levelAfter * 2 + agility);
        }
        character.setUpdatedAt(LocalDateTime.now());
        characterRepository.save(character);

        return new ProgressResult(expBefore, expAfter, levelBefore, levelAfter, levelsGained,
                professionLevelBefore, professionLevelAfter, professionLevelsGained);
    }

    /**
     * 职业轨「从当前职业等级升下一级所需」（视图派生字段，契约 §45.3 / §45.5 ③）：
     *
     * - `profession_id` 为空 → `null`；
     * - 该职业**没有任何启用行** → `null`；
     * - 其余：取「`profession_level ≤ 当前等级`的最大行」的 `required_exp`；当前等级低于最小行
     *   （含 NULL 按 1 读后仍缺行）时按**最后一行**，等级高于最大行时同样是最后一行
     *   （「表外沿用最大行」）。
     */
    @Transactional(readOnly = true)
    public Integer professionExpToNextLevel(CharacterEntity character) {
        if (character == null) {
            return null;
        }
        String professionId = blankToNull(character.getProfessionId());
        if (professionId == null) {
            return null;
        }
        List<CurveRow> curve = curveOf(professionId);
        if (curve.isEmpty()) {
            return null;
        }
        return costToNextLevel(curve, levelOf(character.getProfessionLevel()));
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
     * 一次到账的完整结果（两轨的前后值与升级级数）。调用方据此拼回执视图与操作日志；
     * 无职业时 `professionLevelBefore` / `professionLevelAfter` / `professionLevelsGained` 为 `null`。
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
