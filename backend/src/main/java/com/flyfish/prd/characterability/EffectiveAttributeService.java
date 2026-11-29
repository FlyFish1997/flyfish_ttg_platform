package com.flyfish.prd.characterability;

import com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader;
import com.flyfish.prd.character.CharacterCapModifierSource;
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
 * **角色卡有效属性**的唯一实现（D54，契约 §40.4；规则正本
 * `业务规则契约.md` §16；应用层校验第 59 条）。
 *
 * # 口径
 *
 * 有效属性 = `T_CHARACTER` 基础五项 ＋ **天赋 `EFFECTIVE` 行** ＋ **已装配的被动技能** ＋ **已装备物品**
 * 的 `T_ATTR_VALUE` 求和 ＋ **角色状态**（§41.4：`ACTIVE` 且 `remaining_rounds > 0` 的
 * `T_CHARACTER_STATE` 行）（四路都要求**定义启用**、`attr_code ∈ CHAR_ATTR`、属性行启用）；
 * **不受属性上限约束**（不封顶、不取整）。
 *
 * 四类来源都是**常驻**的（角色状态跨战斗生效、战斗外不递减）：改角色卡的数据（行状态 / 装配 /
 * 装备 / 状态到期）在下一次查询时立刻体现，**没有缓存**（§40.4 第 8 条 / §41.4 第 2、7 条）。
 * **本场战斗增益不在本类**：那是临时来源，由 {@code BattleService} 在战斗公式里叠加
 * （§40.4 第 6 条）；战斗内有效属性 = 本类结果（已含角色状态）＋ 本场生效增益。
 *
 * # 三个容易写错的地方
 *
 * 1. **主动技能不常驻**：技能这一路额外要求定义 `skill_type = PASSIVE`——
 *    主动技能的效果只在施放时生成增益（契约 §39），装配后**不**并入有效属性（§40.4 第 3 条）；
 * 2. **状态过滤在查询里**：天赋行 `EFFECTIVE`（不是 `INVALID`）、技能行 `EQUIPPED`
 *    （不是 `UNEQUIPPED`）、物品行 `HELD` 且 `equip_slot` 非空（散放 / 已移除不算）——
 *    失效 / 拆下 / 卸下后**下一次计算立即不再计入**，不靠调用方记得；
 * 3. **`value = 0` 的行不返回**（§40.3）：视图明细里不出现「来源名 · 属性 +0」这种噪音行；
 *    汇总求和不受影响（加 0 不改变结果）。
 *
 * # 权限
 *
 * 端点 {@code GET /api/characters/{characterId}/effective-attrs} 的判定**复用**
 * {@link CharacterUseAccess}（契约 §39 的「使用物品 / 施放技能」同一套）：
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
public class EffectiveAttributeService implements CharacterCapModifierSource {

    /** 五项属性码（字典 `CHAR_ATTR`，与 `T_CHARACTER` 五列同名同义）。顺序即视图字段顺序。 */
    static final List<String> CHAR_ATTR_CODES = List.of(
            "STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM");

    /** 技能类型码值（字典 `SKILL_TYPE`）：只有被动技能的效果常驻（§40.4 第 3、7 条）。 */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** `T_ATTR_VALUE.status` 的启用码值（字典 `ENABLE_STATUS`，与五张定义表共用同一组码值）。 */
    private static final String ATTR_STATUS_ENABLED = "ENABLED";

    /**
     * 角色状态 `source_type` 的两个码值（字典 **`BATTLE_BUFF_SOURCE`**，契约 §41.2：
     * 角色状态复用这个字典，不新增）。只用于 stateModifiers 里把来源名 join 出来。
     */
    private static final String SOURCE_TYPE_SKILL = "SKILL";
    private static final String SOURCE_TYPE_ITEM = "ITEM";

    /** 来源类别的展示排序：天赋 → 技能 → 物品 → 状态（§40.3；§41.3 追加 STATE）。 */
    private static final int SOURCE_RANK_TALENT = 0;
    private static final int SOURCE_RANK_SKILL = 1;
    private static final int SOURCE_RANK_ITEM = 2;
    private static final int SOURCE_RANK_STATE = 3;

    /** 明细排序：`sourceType` 再 `sourceId`（§40.3）；同一来源内按属性码，保证结果确定可重放。 */
    private static final Comparator<Modifier> MODIFIER_ORDER = Comparator
            .comparingInt((Modifier row) -> sourceRank(row.sourceType()))
            .thenComparing(Modifier::sourceId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Modifier::attrCode, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final JdbcTemplate jdbc;
    private final CharacterUseAccess characterUseAccess;
    /**
     * 战役镜像的**唯一读口**（D161 续）：基础五项在副本表里「精神属性」叫 `spirit_attr`
     * （`spirit` 是当前精神值），这个映射只在 Reader 里有一份，战斗内展示面板用它取 base，
     * 不在这里再写一遍列名映射。
     */
    private final CampaignSnapshotReader campaignSnapshotReader;

    public EffectiveAttributeService(JdbcTemplate jdbc, CharacterUseAccess characterUseAccess,
                                     CampaignSnapshotReader campaignSnapshotReader) {
        this.jdbc = jdbc;
        this.characterUseAccess = characterUseAccess;
        this.campaignSnapshotReader = campaignSnapshotReader;
    }

    /**
     * 一条属性来源明细（内部形状；端点的 `EffectiveAttrModifierView` 由它转换而来）。
     *
     * `sourceType ∈ {TALENT, SKILL, ITEM, STATE}`、`sourceName` = 天赋名 / 技能名 / 物品名 /
     * 状态来源的技能名、`value` 可为负；`remainingRounds` **只有 STATE 有值**。
     */
    public record Modifier(String sourceType, String sourceId, String sourceName,
                           String attrCode, int value, Integer remainingRounds) {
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
                                row.attrCode(), row.value(), row.remainingRounds()))
                        .toList(),
                base.plus(sums(rows)));
    }

    /**
     * 角色卡有效属性（**战役内展示读镜像**，D161 续）：`campaignCharacterId`（战役角色卡 id）非空、
     * 且它是**启用中的 NPC 镜像副本、副本归属这张卡**时，基础五项取
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT` 的 strength / constitution / spirit_attr / agility / charm
     * （空按 0），四路修正取副本表（天赋 / 被动技能 / 物品 / 角色状态，与
     * {@link #residentSumsForCampaign} 同一份明细）；否则原样回 {@link #view(String, String)}——
     * 参数为空 / 玩家卡 / 未镜像 NPC / 副本不属于这张卡时，行为与以前完全一致。
     *
     * <p>返回仍是 {@link EffectiveAttrsDtos.EffectiveAttrsView}：`characterId` 填**原角色卡 id**
     * （前端上下文不变），`effective = base + Σmodifiers`（不封顶、不取整，与实卡读口同一口径）。
     *
     * <p>权限沿用 {@link CharacterUseAccess#requireUsable}（与 {@link #view} 同一入口），
     * 副本参数不放宽也不收紧 404 / 403。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.EffectiveAttrsView viewForCampaign(String characterId,
                                                                 String campaignCharacterId,
                                                                 String viewerId) {
        characterUseAccess.requireUsable(characterId, viewerId, "查看");   // 40406 / 40302
        if (isBlank(campaignCharacterId) || !hasEnabledSnapshotOf(campaignCharacterId, characterId)) {
            return view(characterId, viewerId);
        }
        EffectiveAttrsDtos.AttrValues base = campaignBaseAttributes(campaignCharacterId);
        List<Modifier> rows = campaignModifiers(campaignCharacterId);
        return new EffectiveAttrsDtos.EffectiveAttrsView(
                characterId,
                base,
                rows.stream()
                        .map(row -> new EffectiveAttrsDtos.EffectiveAttrModifierView(
                                row.sourceType(), row.sourceId(), row.sourceName(),
                                row.attrCode(), row.value(), row.remainingRounds()))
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
     * 常驻四路修正明细（不含基础、不含战斗增益）：天赋 `EFFECTIVE` → 被动技能 `EQUIPPED` → 物品
     * `HELD` 且 `equip_slot` 非空 → 角色状态（`ACTIVE` 且 `remaining_rounds > 0`）；
     * 前三路每路都要求**定义启用**、`attr_code ∈ CHAR_ATTR`、属性行启用。
     *
     * **`value = 0` 的行不返回**；**已失效（`EXPIRED`）或 0 回合的状态不出现**（§41.3 / §41.4 第 2 条）；
     * 排序见 {@link #MODIFIER_ORDER}。卡不存在 → 空列表。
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
        rows.addAll(stateModifiers(characterId));
        rows.removeIf(row -> row.value() == 0);   // §40.3：value 为 0 的行不返回
        rows.sort(MODIFIER_ORDER);
        return rows;
    }

    /**
     * 常驻四路之和（逐属性求和、**不封顶**）。战斗侧用它替代（契约 §38）的「物品一路」：
     * `BattleService` 的有效属性 = 基础（它自己的读数）＋ 本方法结果（含角色状态）＋ 本场生效增益。
     *
     * `characterId` 为空（参战者角色卡缺失的坏数据）→ 全 0，与（契约 §38）的读法一致。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues residentSums(String characterId) {
        return sums(modifiers(characterId));
    }

    /**
     * **常驻三路之和**（天赋 `EFFECTIVE` + 已装配被动技能 + 已装备物品），
     * **不含角色状态、不含战斗增益**（契约 §60.1 第 2 条，业务规则 §21.2）。
     *
     * 为什么单独开一个读口而不是给 {@link #residentSums} 加参数：体力上限的公式只认
     * 「角色卡上显示的敏捷去掉临时状态」这一半——它和战斗有效属性的差别**恰好就是角色状态那一路**，
     * 这个差别是口径本身，不该藏在调用方的布尔开关里。天赋 / 被动技能 / 物品三路的过滤条件
     * 仍只有这一份实现（{@link #talentModifiers} / {@link #passiveSkillModifiers} /
     * {@link #itemModifiers}），所以「哪些来源算常驻」不会出现第二份定义。
     *
     * 调用方：`CharacterStaminaStore` 推导体力上限（`等级 × 2 + 有效敏捷`）。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues residentSumsWithoutState(String characterId) {
        if (isBlank(characterId)) {
            return EffectiveAttrsDtos.AttrValues.ZERO;
        }
        List<Modifier> rows = new ArrayList<>();
        rows.addAll(talentModifiers(characterId));
        rows.addAll(passiveSkillModifiers(characterId));
        rows.addAll(itemModifiers(characterId));
        return sums(rows);
    }

    // ==================== 战役内生效卡面的常驻四路（D161，批次 137） ====================

    /**
     * **战役内**常驻四路之和（D161 / 契约 §130）：天赋 / 已装配被动技能 / 已装备物品 / 角色状态
     * 一律读**副本表**（`T_CAMPAIGN_CHARACTER_*_SNAPSHOT`）；没有启用副本行的角色
     * （玩家卡 / 未镜像）回实际卡口径，与 D95 双轨一致。
     */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues residentSumsForCampaign(String campaignCharacterId, String characterId) {
        if (isBlank(characterId)) {
            return EffectiveAttrsDtos.AttrValues.ZERO;
        }
        if (isBlank(campaignCharacterId) || !hasCampaignSnapshot(campaignCharacterId)) {
            return residentSums(characterId);
        }
        return sums(campaignModifiers(campaignCharacterId));
    }

    /** 战役内**常驻三路**之和（不含角色状态；体力上限推导用，D161）。 */
    @Transactional(readOnly = true)
    public EffectiveAttrsDtos.AttrValues residentSumsWithoutStateForCampaign(String campaignCharacterId,
                                                                            String characterId) {
        if (isBlank(characterId)) {
            return EffectiveAttrsDtos.AttrValues.ZERO;
        }
        if (isBlank(campaignCharacterId) || !hasCampaignSnapshot(campaignCharacterId)) {
            return residentSumsWithoutState(characterId);
        }
        List<Modifier> rows = new ArrayList<>();
        rows.addAll(talentSnapshotModifiers(campaignCharacterId));
        rows.addAll(passiveSkillSnapshotModifiers(campaignCharacterId));
        rows.addAll(itemSnapshotModifiers(campaignCharacterId));
        return sums(rows);
    }

    /** 有没有启用副本行——「战役内读副本 / 回实际卡」的唯一开关（D161）。 */
    @Transactional(readOnly = true)
    public boolean hasCampaignSnapshot(String campaignCharacterId) {
        if (isBlank(campaignCharacterId)) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_snapshot"
                        + " where campaign_character_id = ? and status = ?",
                Integer.class, campaignCharacterId, "ENABLED");
        return count != null && count > 0;
    }

    /**
     * 一份**启用中的镜像副本**（`T_CAMPAIGN_CHARACTER_SNAPSHOT`）是否**归属这张实际卡**（D161 续）：
     * 归属真源是 `T_CAMPAIGN_CHARACTER.character_id`，副本表只按 `campaign_character_id` 关联。
     * 玩家卡没有副本行（镜像只给 NPC 卡），所以这条同时就是「是不是 NPC 镜像」的开关。
     */
    private boolean hasEnabledSnapshotOf(String campaignCharacterId, String characterId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_snapshot s"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = s.campaign_character_id"
                        + " where s.campaign_character_id = ? and s.status = ? and cc.character_id = ?",
                Integer.class, campaignCharacterId, "ENABLED", characterId);
        return count != null && count > 0;
    }

    /**
     * 副本行的基础五项（D161 续）：复用 {@link CampaignSnapshotReader} 的生效卡面读数——
     * 副本表的「精神属性」列叫 `spirit_attr`（`spirit` 是当前精神值），这个映射只在 Reader 里有一份；
     * 空值按 0、读不到时全 0。
     */
    private EffectiveAttrsDtos.AttrValues campaignBaseAttributes(String campaignCharacterId) {
        CampaignSnapshotReader.EffectiveStats stats =
                campaignSnapshotReader.statsOf(campaignCharacterId);
        if (stats == null) {
            return EffectiveAttrsDtos.AttrValues.ZERO;
        }
        return new EffectiveAttrsDtos.AttrValues(
                stats.strength(), stats.constitution(), stats.spirit(),
                stats.agility(), stats.charm());
    }

    /**
     * 副本侧四路明细（D161 续）：天赋 / 被动技能 / 物品 / 角色状态，`value = 0` 过滤 +
     * {@link #MODIFIER_ORDER} 排序——与实卡 {@link #modifiers(String)} 同一口径。
     * 战役内求和与 `viewForCampaign` 的明细共用这一份，不各拼一遍。
     */
    private List<Modifier> campaignModifiers(String campaignCharacterId) {
        List<Modifier> rows = new ArrayList<>();
        rows.addAll(talentSnapshotModifiers(campaignCharacterId));
        rows.addAll(passiveSkillSnapshotModifiers(campaignCharacterId));
        rows.addAll(itemSnapshotModifiers(campaignCharacterId));
        rows.addAll(stateSnapshotModifiers(campaignCharacterId));
        rows.removeIf(row -> row.value() == 0);
        rows.sort(MODIFIER_ORDER);
        return rows;
    }

    // ---------- 副本侧四路 SQL（与实际卡四路逐条对应，只换表与过滤列） ----------

    private List<Modifier> talentSnapshotModifiers(String campaignCharacterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, ct.talent_id as source_id,"
                        + " t.talent_name as source_name"
                        + " from public.t_campaign_character_talent_snapshot ct"
                        + " join public.t_talent t on t.talent_id = ct.talent_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = ct.talent_id"
                        + " where ct.campaign_character_id = ? and ct.status = ? and t.status = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by ct.talent_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.TALENT, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value")), null),
                AttrOwnerTypes.TALENT, campaignCharacterId, TalentHoldStatuses.EFFECTIVE,
                TalentStatuses.ENABLED, ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    private List<Modifier> passiveSkillSnapshotModifiers(String campaignCharacterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, cs.skill_id as source_id,"
                        + " s.skill_name as source_name"
                        + " from public.t_campaign_character_skill_snapshot cs"
                        + " join public.t_skill s on s.skill_id = cs.skill_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = cs.skill_id"
                        + " where cs.campaign_character_id = ? and cs.status = ? and s.status = ?"
                        + "   and s.skill_type = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by cs.skill_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.SKILL, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value")), null),
                AttrOwnerTypes.SKILL, campaignCharacterId, SkillHoldStatuses.EQUIPPED,
                SkillStatuses.ENABLED, SKILL_TYPE_PASSIVE, ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    private List<Modifier> itemSnapshotModifiers(String campaignCharacterId) {
        return jdbc.query(
                "select av.attr_code, av.num_value, ci.item_id as source_id,"
                        + " i.item_name as source_name"
                        + " from public.t_campaign_character_item_snapshot ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " join public.t_attr_value av"
                        + "   on av.owner_type = ? and av.owner_id = ci.item_id"
                        + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot is not null"
                        + "   and i.status = ?"
                        + "   and av.status = ? and av.attr_code in (?, ?, ?, ?, ?)"
                        + " order by ci.item_id, av.attr_code",
                (rs, rowNum) -> new Modifier(
                        AttrOwnerTypes.ITEM, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("num_value")), null),
                AttrOwnerTypes.ITEM, campaignCharacterId, HoldStatuses.HELD, ItemStatuses.ENABLED,
                ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    private List<Modifier> stateSnapshotModifiers(String campaignCharacterId) {
        return jdbc.query(
                "select st.attr_code, st.modifier_value, st.source_id, st.source_type,"
                        + " st.remaining_rounds, coalesce(s.skill_name, i.item_name) as source_name"
                        + " from public.t_campaign_character_state_snapshot st"
                        + " left join public.t_skill s"
                        + "   on st.source_type = ? and s.skill_id = st.source_id"
                        + " left join public.t_item i"
                        + "   on st.source_type = ? and i.item_id = st.source_id"
                        + " where st.campaign_character_id = ? and st.status = ? and st.remaining_rounds > 0"
                        + "   and st.attr_code in (?, ?, ?, ?, ?)"
                        + " order by st.source_id, st.attr_code, st.created_at, st.source_state_id",
                (rs, rowNum) -> new Modifier(
                        CharacterStates.VIEW_SOURCE_STATE, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("modifier_value")),
                        rs.getObject("remaining_rounds", Integer.class)),
                SOURCE_TYPE_SKILL, SOURCE_TYPE_ITEM, campaignCharacterId, CharacterStates.ACTIVE,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    /**
     * 上限公式（契约 §89 / 业务规则 §41）要的「对应属性常驻修正」。
     *
     * <p>只取 {@link #residentSumsWithoutState} 的体质 / 精神两项——求和与过滤条件仍是那一份唯一实现，
     * 本方法只做形状转换（{@link CharacterCapModifierSource} 是 `character` 包侧的反向接口，
     * 避免 `character` ↔ `characterability` 互相依赖）。
     */
    @Override
    @Transactional(readOnly = true)
    public CharacterCapModifierSource.Modifiers residentModifiersOf(String characterId) {
        EffectiveAttrsDtos.AttrValues values = residentSumsWithoutState(characterId);
        if (values == null) {
            return CharacterCapModifierSource.Modifiers.ZERO;
        }
        return new CharacterCapModifierSource.Modifiers(values.constitution(), values.spirit());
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
                        toInt(rs.getBigDecimal("num_value")), null),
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
                        toInt(rs.getBigDecimal("num_value")), null),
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
                        toInt(rs.getBigDecimal("num_value")), null),
                AttrOwnerTypes.ITEM, characterId, HoldStatuses.HELD, ItemStatuses.ENABLED,
                ATTR_STATUS_ENABLED,
                CHAR_ATTR_CODES.get(0), CHAR_ATTR_CODES.get(1), CHAR_ATTR_CODES.get(2),
                CHAR_ATTR_CODES.get(3), CHAR_ATTR_CODES.get(4));
    }

    // ---------- 角色状态：ACTIVE + remaining_rounds > 0（§41.4 第 2 条） ----------

    /**
     * 角色状态的修正明细：`T_CHARACTER_STATE`（挂角色卡）→ `status = ACTIVE` 且
     * `remaining_rounds > 0` → `attr_code ∈ CHAR_ATTR`；**EXPIRED / 0 回合的行不出现**。
     *
     * `sourceType` 在视图里统一显示成 `STATE`（{@link CharacterStates#VIEW_SOURCE_STATE}），
     * 来源名取来源定义的名字（技能名；若将来物品也产生状态则取物品名），
     * `remainingRounds` 带回该行的剩余回合（§41.3）。
     */
    private List<Modifier> stateModifiers(String characterId) {
        return jdbc.query(
                "select st.attr_code, st.modifier_value, st.source_id, st.source_type,"
                        + " st.remaining_rounds, coalesce(s.skill_name, i.item_name) as source_name"
                        + " from public.t_character_state st"
                        + " left join public.t_skill s"
                        + "   on st.source_type = ? and s.skill_id = st.source_id"
                        + " left join public.t_item i"
                        + "   on st.source_type = ? and i.item_id = st.source_id"
                        + " where st.character_id = ? and st.status = ? and st.remaining_rounds > 0"
                        + "   and st.attr_code in (?, ?, ?, ?, ?)"
                        + " order by st.source_id, st.attr_code, st.created_at, st.state_id",
                (rs, rowNum) -> new Modifier(
                        CharacterStates.VIEW_SOURCE_STATE, rs.getString("source_id"),
                        rs.getString("source_name"), rs.getString("attr_code"),
                        toInt(rs.getBigDecimal("modifier_value")),
                        rs.getObject("remaining_rounds", Integer.class)),
                SOURCE_TYPE_SKILL, SOURCE_TYPE_ITEM, characterId, CharacterStates.ACTIVE,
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
        if (CharacterStates.VIEW_SOURCE_STATE.equals(sourceType)) {
            return SOURCE_RANK_STATE;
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
