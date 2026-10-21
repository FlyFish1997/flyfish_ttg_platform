package com.flyfish.prd.characterability;

import com.flyfish.prd.character.CharacterUseAccess;
import com.flyfish.prd.item.AttrOwnerTypes;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentStatuses;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * **角色卡有效属性**的唯一实现（批次 33 / D54，契约 §40.4；规则正本
 * `业务规则契约.md` §16；应用层校验第 59 条）。
 *
 * # 口径
 *
 * 有效属性 = `T_CHARACTER` 基础五项 ＋ **天赋 `EFFECTIVE` 行** ＋ **已装配的被动技能** ＋ **已装备物品**
 * 的 `T_ATTR_VALUE` 求和（三路都要求**定义启用**、`attr_code ∈ CHAR_ATTR`、属性行启用）；
 * **不受属性上限约束**（不封顶、不取整）。
 *
 * 三类来源都是**常驻**的：改角色卡的数据（行状态 / 装配 / 装备）在下一次查询时立刻体现，
 * **没有缓存**（§40.4 第 8 条）。**本场战斗增益不在本类**：那是临时来源，由
 * {@code BattleService} 在战斗公式里叠加（§40.4 第 6 条）。
 *
 * # 三个容易写错的地方
 *
 * 1. **主动技能不常驻**：技能这一路额外要求定义 `skill_type = PASSIVE`——
 *    主动技能的效果只在施放时生成增益（批次 32），装配后**不**并入有效属性（§40.4 第 3 条）；
 * 2. **状态过滤在查询里**：天赋行 `EFFECTIVE`（不是 `INVALID`）、技能行 `EQUIPPED`
 *    （不是 `UNEQUIPPED`）、物品行 `HELD` 且 `equip_slot` 非空（散放 / 已移除不算）——
 *    失效 / 拆下 / 卸下后**下一次计算立即不再计入**，不靠调用方记得；
 * 3. **`value = 0` 的行不返回**（§40.3）：视图明细里不出现「来源名 · 属性 +0」这种噪音行；
 *    汇总求和不受影响（加 0 不改变结果）。
 *
 * # 权限
 *
 * 端点 {@code GET /api/characters/{characterId}/effective-attrs} 的判定**复用**
 * {@link CharacterUseAccess}（批次 32 的「使用物品 / 施放技能」同一套）：
 * **卡主**，或该角色**未结束战役**（`PREPARING / ONGOING`）的店家 / 管理员 → 放行；
 * 其它人 → `40302`；角色不可见 → `40406`。本类不自己再写一份判权。
 *
 * # 战斗侧怎么用
 *
 * {@code BattleService} 不重复三路 SQL：它调 {@link #residentSums(String)} 拿到**常驻三路之和**
 * （不含基础，因为它自己已经有基础属性读数），再把本场 `remaining_rounds > 0` 的增益加上去。
 * 于是「战斗有效属性 = 角色卡有效属性 + 临时增益」只有一个来源口径（§40.4 第 6 条）。
 */
@Service
public class EffectiveAttributeService {

    /** 五项属性码（字典 `CHAR_ATTR`，与 `T_CHARACTER` 五列同名同义）。顺序即视图字段顺序。 */
    static final List<String> CHAR_ATTR_CODES = List.of(
            "STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM");

    /** 技能类型码值（字典 `SKILL_TYPE`）：只有被动技能的效果常驻（§40.4 第 3、7 条）。 */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** `T_ATTR_VALUE.status` 的启用码值（字典 `ENABLE_STATUS`，与五张定义表共用同一组码值）。 */
    private static final String ATTR_STATUS_ENABLED = "ENABLED";

    /** 来源类别的展示排序：天赋 → 技能 → 物品（§40.3）。 */
    private static final int SOURCE_RANK_TALENT = 0;
    private static final int SOURCE_RANK_SKILL = 1;
    private static final int SOURCE_RANK_ITEM = 2;

    /** 明细排序：`sourceType` 再 `sourceId`（§40.3）；同一来源内按属性码，保证结果确定可重放。 */
    private static final Comparator<Modifier> MODIFIER_ORDER = Comparator
            .comparingInt((Modifier row) -> sourceRank(row.sourceType()))
            .thenComparing(Modifier::sourceId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Modifier::attrCode, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final JdbcTemplate jdbc;
    private final CharacterUseAccess characterUseAccess;

    public EffectiveAttributeService(JdbcTemplate jdbc, CharacterUseAccess characterUseAccess) {
        this.jdbc = jdbc;
        this.characterUseAccess = characterUseAccess;
    }

    /**
     * 一条属性来源明细（内部形状；端点的 `EffectiveAttrModifierView` 由它转换而来）。
     *
     * `sourceType ∈ {TALENT, SKILL, ITEM}`、`sourceName` = 天赋名 / 技能名 / 物品名、`value` 可为负。
     */
    public record Modifier(String sourceType, String sourceId, String sourceName,
                           String attrCode, int value) {
    }

    // ==================== 端点（§40.3） ====================

    /**
     * 角色卡有效属性视图（只读、无副作用）：权限 → 基础 → 三路明细 → 汇总。
     *
     * 权限复用 {@link CharacterUseAccess}：卡主 / 该角色未结束战役的店家 → 放行，
     * 其它人 → `40302`；角色不可见 → `40406`（契约 §40.5）。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.EffectiveAttrsView view(String characterId, String viewerId) {
        characterUseAccess.requireUsable(characterId, viewerId, "查看");   // 40406 / 40302
        EffectiveAttrsDtos.AttrValues base = baseAttributes(characterId);
        List<Modifier> rows = modifiers(characterId);
        return new EffectiveAttrsDtos.EffectiveAttrsView(
                characterId,
                base,
                rows.stream()
                        .map(row -> new EffectiveAttrsDtos.EffectiveAttrModifierView(
                                row.sourceType(), row.sourceId(), row.sourceName(),
                                row.attrCode(), row.value()))
                        .toList(),
                base.plus(sums(rows)));
    }

    // ==================== 计算（§40.4） ====================

    /**
     * `T_CHARACTER` 基础五项（NULL 按 0）；卡不存在 / 没读到时返回全 0。
     *
     * 端点已经过权限判定（卡必然存在），这里的兜底只防「数据被外力改坏」时抛 500。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues baseAttributes(String characterId) {
        if (isBlank(characterId)) {
            return EffectiveAttrsDtos.AttrValues.ZERO;
        }
        return jdbc.query(
                "select strength, constitution, spirit, agility, charm"
                        + " from public.t_character where character_id = ?",
                rs -> rs.next() ? new EffectiveAttrsDtos.AttrValues(
                        nz(rs, "strength"), nz(rs, "constitution"), nz(rs, "spirit"),
                        nz(rs, "agility"), nz(rs, "charm")) : EffectiveAttrsDtos.AttrValues.ZERO,
                characterId);
    }

    /**
     * 常驻三路修正明细（不含基础、不含战斗增益）：天赋 `EFFECTIVE` → 被动技能 `EQUIPPED` → 物品
     * `HELD` 且 `equip_slot` 非空；每路都要求**定义启用**、`attr_code ∈ CHAR_ATTR`、属性行启用。
     *
     * **`value = 0` 的行不返回**；排序见 {@link #MODIFIER_ORDER}。卡不存在 → 空列表。
     */
    @Transactional(readOnly = true)
    public List<Modifier> modifiers(String characterId) {
        if (isBlank(characterId)) {
            return List.of();
        }
        List<Modifier> rows = new ArrayList<>();
        rows.addAll(talentModifiers(characterId));
        rows.addAll(passiveSkillModifiers(characterId));
        rows.addAll(itemModifiers(characterId));
        rows.removeIf(row -> row.value() == 0);   // §40.3：value 为 0 的行不返回
        rows.sort(MODIFIER_ORDER);
        return rows;
    }

    /**
     * 常驻三路之和（逐属性求和、**不封顶**）。战斗侧用它替代批次 31 的「物品一路」：
     * `BattleService` 的有效属性 = 基础（它自己的读数）＋ 本方法结果 ＋ 本场生效增益。
     *
     * `characterId` 为空（参战者角色卡缺失的坏数据）→ 全 0，与批次 31 的读法一致。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues residentSums(String characterId) {
        return sums(modifiers(characterId));
    }

    // ---------- 天赋：EFFECTIVE 行 + 定义 ENABLED + 属性行 ENABLED ----------

    private List<Modifier> talentModifiers(String characterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, ct.talent_id as source_id,"
                        + " t.talent_name as source_name"
                        + " from public.t_character_talent ct"
                        + " join public.t_talent t on t.talent_id = ct.talent_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = ct.talent_id"
                        + " where ct.character_id = ? and ct.status = ? and t.status = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by ct.talent_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.TALENT, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value"))),
                AttrOwnerTypes.TALENT, characterId, TalentHoldStatuses.EFFECTIVE,
                TalentStatuses.ENABLED, ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    // ---------- 被动技能：EQUIPPED 行 + 定义 ENABLED 且 PASSIVE + 属性行 ENABLED ----------

    private List<Modifier> passiveSkillModifiers(String characterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, cs.skill_id as source_id,"
                        + " s.skill_name as source_name"
                        + " from public.t_character_skill cs"
                        + " join public.t_skill s on s.skill_id = cs.skill_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = cs.skill_id"
                        + " where cs.character_id = ? and cs.status = ? and s.status = ?"
                        + "   and s.skill_type = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by cs.skill_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.SKILL, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value"))),
                AttrOwnerTypes.SKILL, characterId, SkillHoldStatuses.EQUIPPED,
                SkillStatuses.ENABLED, SKILL_TYPE_PASSIVE, ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    // ---------- 物品：HELD + equip_slot 非空 + 定义 ENABLED + 属性行 ENABLED ----------

    private List<Modifier> itemModifiers(String characterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, ci.item_id as source_id,"
                        + " i.item_name as source_name"
                        + " from public.t_character_item ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = ci.item_id"
                        + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is not null"
                        + "   and i.status = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by ci.item_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.ITEM, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value"))),
                AttrOwnerTypes.ITEM, characterId, HoldStatuses.HELD, ItemStatuses.ENABLED,
                ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    // ---------- 小工具 ----------

    /** 明细逐项求和（不封顶、不取整）。 */
    private static EffectiveAttrsDtos.AttrValues sums(List<Modifier> rows) {
        int[] sums = new int[CHAR_ATTR_CODES.size()];
        for (Modifier row : rows) {
            int index = CHAR_ATTR_CODES.indexOf(row.attrCode());
            if (index >= 0) {
                sums[index] += row.value();
            }
        }
        return new EffectiveAttrsDtos.AttrValues(
                sums[0], sums[1], sums[2], sums[3], sums[4]);
    }

    private static int sourceRank(String sourceType) {
        if (AttrOwnerTypes.TALENT.equals(sourceType)) {
            return SOURCE_RANK_TALENT;
        }
        if (AttrOwnerTypes.SKILL.equals(sourceType)) {
            return SOURCE_RANK_SKILL;
        }
        return SOURCE_RANK_ITEM;
    }

    /** `num_value` 的两位小数按整型截断（契约的 `value` 是整型，全量为整数）。 */
    private static int toInt(BigDecimal value) {
        return value == null ? 0 : value.intValue();
    }

    /** 列可能为空（历史行 / 建卡时数值列恒为空）→ 按 0 参与计算。 */
    private static int nz(java.sql.ResultSet rs, String column) {
        try {
            return rs.getInt(column);
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("读取列 " + column + " 失败", ex);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
