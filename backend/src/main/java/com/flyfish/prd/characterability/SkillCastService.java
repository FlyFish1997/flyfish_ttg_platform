package com.flyfish.prd.characterability;

import com.flyfish.prd.character.CharacterUseAccess;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.skill.SkillStatuses;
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
 * 施放技能（批次 32 / D53，契约 §39.5；应用层校验第 58 条）。
 *
 * 两条入口共用 {@link #prepareCast}（前置 + 扣点）：
 *
 * 1. **战斗外**（本类的 {@link #cast}，`POST /api/characters/{characterId}/skills/{characterSkillId}/cast`）：
 *    只按 §39.5 第 1、2 条执行并写 `T_OPERATION_LOG`（第 6 条）；**不生成增益、不改生命值**。
 * 2. **战斗内**（`BattleService` 的 `SKILL_CAST` 行动）：调用 {@link #prepareCast} 后，
 *    再要求 `buff_duration_rounds ≥ 1` 且有可施放效果行（否则 `40938`），
 *    用 {@link #requireBattleEffects} 拿到效果行、由 `BattleService` 生成 `T_BATTLE_BUFF` 并写行动记录。
 *
 * ## 校验顺序（§39.5 第 1–2 条，顺序本身就是判据）
 *
 * 1. 技能定义存在（`40423`）且 `status = ENABLED`（否则 `40423`）；
 * 2. 角色已拥有该技能且 `T_CHARACTER_SKILL.status = EQUIPPED`（否则 `40000`「技能未装配」）；
 * 3. 按定义扣点：`cost_amount = 0` / 类型为空 → 不扣；`PROFESSION` → `profession_point`、
 *    `MIND` → `mind_point`；不足 → `40937`；扣到 0 为止，**不得为负**。
 * 4. **被动技能不得施放**（批次 33 / 契约 §40.4 第 7 条）：定义 `skill_type = PASSIVE` → `40938`
 *    （被动技能「装配即生效」，走有效属性而不是施放增益）。这一判在「定义启用」之后、
 *    「已装配」之前——它是**定义自身的属性**，与角色装配状态无关；只按字典 `SKILL_TYPE` 判，
 *    不按技能名或效果行内容猜（§40.7 效力边界 ⑥）。
 *
 * 「定义停用」也是 `40423` 而不是 `40000`：§39.5 第 1 条把两者写在同一句里
 * （与「授予 / 装配」时定义停用 → `40000` 的口径不同，那两条在 §37.4）。
 */
@Service
public class SkillCastService {

    /** 字典 {@code POINT_TYPE} 的两个码值（§39.5 第 2 条）：只有它们对应可扣的点数池。 */
    private static final String POINT_PROFESSION = "PROFESSION";
    private static final String POINT_MIND = "MIND";

    /**
     * 字典 {@code SKILL_TYPE} 的「被动」（批次 33 / §40.4 第 7 条）：
     * **被动技能装配即生效，不得施放**——放进来就 `40938`（`SKILL_NOT_CASTABLE`）。
     */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** 可施放效果行的属性码白名单（字典 {@code CHAR_ATTR} 的五个码值，§39.5 第 3 条）。 */
    private static final List<String> CHAR_ATTR_CODES = List.of(
            "STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM");

    private final CharacterSkillRepository characterSkillRepository;
    private final CharacterUseAccess characterUseAccess;
    private final OperationLogService operationLogService;
    private final JdbcTemplate jdbc;

    public SkillCastService(CharacterSkillRepository characterSkillRepository,
                            CharacterUseAccess characterUseAccess,
                            OperationLogService operationLogService,
                            JdbcTemplate jdbc) {
        this.characterSkillRepository = characterSkillRepository;
        this.characterUseAccess = characterUseAccess;
        this.operationLogService = operationLogService;
        this.jdbc = jdbc;
    }

    /** 一次施放的「前置 + 扣点」结果（战斗内外共用的中间值）。 */
    public record CastInfo(
            String skillId,
            String skillName,
            String pointType,
            Integer costAmount,
            Integer pointBefore,
            Integer pointAfter,
            Integer buffDurationRounds) {
    }

    /** 一条可施放的效果行（`T_ATTR_VALUE`，`owner_type = SKILL`）。 */
    public record SkillEffect(String attrCode, Integer numValue) {
    }

    /**
     * **战斗外**施放技能（卡主，或该角色未结束战役的店家）。
     *
     * 权限判定见 {@link CharacterUseAccess}（`40406` / `40302`）；行不存在 / 不属于该卡 → `40424`；
     * 之后按 §39.5 第 1、2 条判并扣点，写 `SKILL_CAST` 操作日志（第 6 条）。
     * **不产生任何战斗数值效果**（§39.1「不做」）。
     */
    @Transactional
    public CharacterAbilityDtos.SkillCastView cast(String characterId, String characterSkillId,
                                                   String userId) {
        characterUseAccess.requireUsable(characterId, userId, "施放技能");   // 40406 / 40302
        CharacterSkillEntity row = characterSkillRepository
                .findByCharacterSkillIdAndCharacterId(characterSkillId, characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ABILITY_NOT_FOUND));   // 40424
        CastInfo info = prepareCast(characterId, row.getSkillId());           // 40423 / 40000 / 40937

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("skillId", info.skillId());
        detail.put("pointType", info.pointType());
        detail.put("costAmount", info.costAmount());
        detail.put("pointBefore", info.pointBefore());
        detail.put("pointAfter", info.pointAfter());
        operationLogService.record(userId, OperationLogActions.SKILL_CAST,
                OperationLogActions.TARGET_CHARACTER, characterId, detail);

        return new CharacterAbilityDtos.SkillCastView(
                characterId, characterSkillId, info.skillId(), info.skillName(),
                info.pointType(), info.costAmount(), info.pointBefore(), info.pointAfter());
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
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillId 必填");   // 40000
        }
        SkillRow skill = skillRow(skillId);
        if (skill == null || !SkillStatuses.ENABLED.equals(skill.status())) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND, "技能定义不存在或已停用");   // 40423
        }
        // 批次 33 / §40.4 第 7 条：被动技能**不得施放**（装配即生效）→ 40938。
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

        // 扣点（§39.5 第 2 条）：类型为空或数量 0 → 不扣
        String pointType = blankToNull(skill.costPointType());
        int costAmount = skill.costAmount() == null ? 0 : skill.costAmount();
        Integer pointBefore = null;
        Integer pointAfter = null;
        if (pointType != null && costAmount > 0) {
            String column = pointColumn(pointType);                                  // 40000
            Integer current = currentPoint(characterId, column);                     // 40400
            int currentValue = current == null ? 0 : current;
            if (currentValue < costAmount) {
                throw new BizException(ErrorCode.POINT_NOT_ENOUGH);                  // 40937
            }
            pointBefore = currentValue;
            pointAfter = currentValue - costAmount;                                  // 扣到 0 为止，不为负
            jdbc.update("update public.t_character set " + column + " = ?, updated_at = ?"
                    + " where character_id = ?", pointAfter, LocalDateTime.now(), characterId);
        }

        return new CastInfo(skill.skillId(), skill.skillName(), pointType, costAmount,
                pointBefore, pointAfter, skill.buffDurationRounds());
    }

    /**
     * 战斗内施放要求的**可施放效果行**（§39.5 第 3 条）：没有 → `40938`。
     *
     * 只认 `T_ATTR_VALUE` 里 `owner_type = SKILL`、`owner_id = skill_id`、启用、且
     * `attr_code ∈ CHAR_ATTR` 的行（§39.5 第 4 条：按每条效果行生成一条 `T_BATTLE_BUFF`）。
     */
    @Transactional(readOnly = true)
    public List<SkillEffect> requireBattleEffects(String skillId) {
        List<SkillEffect> effects = effectRows(skillId);
        if (effects.isEmpty()) {
            throw new BizException(ErrorCode.SKILL_NOT_CASTABLE);   // 40938
        }
        return effects;
    }

    // ---------- 取值 ----------

    private SkillRow skillRow(String skillId) {
        return jdbc.query(
                "select skill_id, skill_name, skill_type, status, cost_point_type, cost_amount,"
                        + " buff_duration_rounds from public.t_skill where skill_id = ?",
                rs -> rs.next() ? new SkillRow(
                        rs.getString("skill_id"), rs.getString("skill_name"),
                        rs.getString("skill_type"), rs.getString("status"),
                        rs.getString("cost_point_type"), rs.getObject("cost_amount", Integer.class),
                        rs.getObject("buff_duration_rounds", Integer.class)) : null,
                skillId);
    }

    /** 点数类型码值 → `T_CHARACTER` 的列名（只认字典 {@code POINT_TYPE} 的两个码值）。 */
    private String pointColumn(String pointType) {
        return switch (pointType) {
            case POINT_PROFESSION -> "profession_point";
            case POINT_MIND -> "mind_point";
            default -> throw new BizException(ErrorCode.PARAM_INVALID,
                    "技能定义的点数类型不是已知码值：" + pointType);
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

    /** 技能定义里施放要用的七列（批次 33 加 `skill_type`：被动技能不得施放）。 */
    private record SkillRow(String skillId, String skillName, String skillType, String status,
                            String costPointType, Integer costAmount, Integer buffDurationRounds) {
    }
}
