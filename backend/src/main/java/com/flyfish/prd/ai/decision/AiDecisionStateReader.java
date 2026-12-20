package com.flyfish.prd.ai.decision;

import com.flyfish.prd.buff.BuffEffectTargets;
import com.flyfish.prd.campaignbuff.CampaignBuffTypes;
import com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.characterability.EffectiveAttrsDtos;
import com.flyfish.prd.characterability.EffectiveAttributeService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.persona.CharacterPersonaService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 决策协议 v2.0 的 {@code npc} 与 {@code state} 取数（PRD-04 / PRD-05 的视野段）。
 *
 * <p>全部读战役内生效口径：
 * <ul>
 *   <li>数值 / 等级 / 职业等级：{@link CampaignSnapshotReader#statsOf}</li>
 *   <li>五维：生效基础五项 + {@link EffectiveAttributeService#residentSumsForCampaign}（天赋 / 被动 / 装备 / 角色状态副本）
 *       + 本战役 {@code T_CAMPAIGN_BUFF} 的 ATTR 增减益之和（与战斗公式同一算法）</li>
 *   <li>装备 / 背包 / 技能 / 天赋：NPC 读 {@code T_CAMPAIGN_CHARACTER_*_SNAPSHOT}，玩家卡回实际卡表</li>
 *   <li>增减益：{@code T_CAMPAIGN_BUFF}（CHARACTER，remaining_rounds &lt;&gt; 0）关联定义表</li>
 *   <li>三种本回合已用标志：当前回合 {@code T_CAMPAIGN_ACTION} 中该行动者是否存在对应动作类型</li>
 * </ul>
 */
@Component
public class AiDecisionStateReader {

    private static final String HELD = "HELD";
    private static final String EQUIPPED = "EQUIPPED";
    private static final String EFFECTIVE = "EFFECTIVE";
    private static final String ENABLED = "ENABLED";

    private final JdbcTemplate jdbc;
    private final CampaignSnapshotReader snapshotReader;
    private final EffectiveAttributeService effectiveAttributeService;
    private final CharacterPersonaService characterPersonaService;
    private final AiDecisionVisionReader visionReader;

    public AiDecisionStateReader(JdbcTemplate jdbc,
                                 CampaignSnapshotReader snapshotReader,
                                 EffectiveAttributeService effectiveAttributeService,
                                 CharacterPersonaService characterPersonaService,
                                 AiDecisionVisionReader visionReader) {
        this.jdbc = jdbc;
        this.snapshotReader = snapshotReader;
        this.effectiveAttributeService = effectiveAttributeService;
        this.characterPersonaService = characterPersonaService;
        this.visionReader = visionReader;
    }

    public record NpcAndState(AiDecisionContext.Npc npc, AiDecisionContext.State state) {
    }

    /** 读取 NPC 与角色状态；视野快照由上层一次解析后传入，避免重复计算。 */
    public NpcAndState read(String campaignId, String campaignCharacterId, CharacterEntity character,
                            int roundNo, AiDecisionVisionReader.ActorVision vision) {
        CampaignSnapshotReader.EffectiveStats stats = snapshotReader.statsOf(campaignCharacterId);
        if (stats == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "AI 请求上下文缺失：战役角色 " + campaignCharacterId + " 没有生效的角色数值");
        }
        CharacterPersonaService.BoundPersona bound = characterPersonaService.requireDecisionPersona(character);
        String name = stats.characterName();
        if (name == null || name.isBlank()) {
            name = character.getCharacterName();
        }
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 请求上下文缺失：角色名称");
        }
        String professionId = stats.professionId();
        String profession = professionId == null || professionId.isBlank() ? null : professionName(professionId);
        Integer professionLevel = professionId == null || professionId.isBlank() ? null : stats.professionLevel();

        EffectiveAttrsDtos.AttrValues base = new EffectiveAttrsDtos.AttrValues(
                stats.strength(), stats.constitution(), stats.spirit(), stats.agility(), stats.charm());
        EffectiveAttrsDtos.AttrValues resident = effectiveAttributeService
                .residentSumsForCampaign(campaignCharacterId, character.getCharacterId());
        EffectiveAttrsDtos.AttrValues total = base.plus(resident).plus(campaignBuffAttrBonus(campaignId, campaignCharacterId));
        AiDecisionContext.Attributes attributes = new AiDecisionContext.Attributes(
                total.strength(), total.constitution(), total.spirit(), total.agility(), total.charm());

        Map<String, Map<String, String>> labels = dictionaryLabels();
        boolean mirror = stats.source() == CampaignSnapshotReader.EffectiveStats.Source.SNAPSHOT;
        List<AiDecisionContext.Equipment> equipment = equipment(campaignCharacterId, character.getCharacterId(), mirror,
                labels.getOrDefault("EQUIP_SLOT", Map.of()), labels.getOrDefault("ITEM_TYPE", Map.of()));
        List<AiDecisionContext.Item> items = items(campaignCharacterId, character.getCharacterId(), mirror);
        List<AiDecisionContext.Skill> skills = skills(campaignCharacterId, character.getCharacterId(), mirror,
                labels.getOrDefault("SKILL_TYPE", Map.of()));
        List<AiDecisionContext.Talent> talents = talents(campaignCharacterId, character.getCharacterId(), mirror);
        List<AiDecisionContext.Buff> buffs = buffs(campaignId, campaignCharacterId,
                labels.getOrDefault("BUFF_CATEGORY", Map.of()));

        Set<String> acted = actedTypesThisRound(campaignId, campaignCharacterId, roundNo);
        AiDecisionContext.State state = new AiDecisionContext.State(
                name,
                stats.level(),
                profession,
                professionLevel,
                stats.healthPoint(),
                stats.maxHealthPoint(),
                stats.spiritPoint(),
                stats.maxSpiritPoint(),
                stats.staminaPoint(),
                stats.professionPoint(),
                stats.mindPoint(),
                attributes,
                acted.contains("WEAPON_DAMAGE"),
                acted.contains("SAY"),
                acted.contains("EXPLORE"),
                equipment,
                items,
                skills,
                talents,
                buffs,
                visionReader.visionCells(vision),
                visionReader.visibleCharacters(campaignId, campaignCharacterId, vision));
        AiDecisionContext.Npc npc = new AiDecisionContext.Npc(
                campaignCharacterId, character.getCharacterId(), name, bound.aiCenterPersonaId());
        return new NpcAndState(npc, state);
    }

    /** 当前回合该行动者已有行动记录的动作类型（仅三类状态标志 + 赠予，供工具裁剪复用）。 */
    public Set<String> actedTypesThisRound(String campaignId, String campaignCharacterId, int roundNo) {
        Set<String> acted = new LinkedHashSet<>();
        jdbc.query(
                "select distinct action_type from public.t_campaign_action"
                        + " where campaign_id = ? and round_no = ? and actor_campaign_character_id = ?"
                        + " and action_type in ('WEAPON_DAMAGE', 'SAY', 'EXPLORE', 'GIVE_ITEM')",
                rs -> {
                    String type = rs.getString("action_type");
                    if (type != null) {
                        acted.add(type);
                    }
                },
                campaignId, roundNo, campaignCharacterId);
        return Set.copyOf(acted);
    }

    private String professionName(String professionId) {
        List<String> rows = jdbc.query("select profession_name from public.t_profession where profession_id = ?",
                (rs, rowNum) -> rs.getString(1), professionId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 本战役该角色身上的 ATTR 增减益之和（与 BattleService#campaignBuffAttrBonus 同一口径）。 */
    private EffectiveAttrsDtos.AttrValues campaignBuffAttrBonus(String campaignId, String campaignCharacterId) {
        Map<String, Integer> sums = new HashMap<>();
        jdbc.query(
                "select e.attr_code as attr_code, coalesce(sum(e.effect_value), 0) as total"
                        + " from public.t_campaign_buff b"
                        + " join public.t_buff_effect e on e.buff_id = b.buff_id"
                        + " where b.campaign_id = ? and b.target_type = ? and b.target_id = ?"
                        + "   and b.remaining_rounds <> 0 and e.effect_target = ?"
                        + " group by e.attr_code",
                rs -> {
                    String code = rs.getString("attr_code");
                    if (code != null) {
                        sums.merge(code, rs.getInt("total"), Integer::sum);
                    }
                },
                campaignId, CampaignBuffTypes.CHARACTER, campaignCharacterId, BuffEffectTargets.ATTR);
        return new EffectiveAttrsDtos.AttrValues(
                sums.getOrDefault("STRENGTH", 0), sums.getOrDefault("CONSTITUTION", 0),
                sums.getOrDefault("SPIRIT", 0), sums.getOrDefault("AGILITY", 0), sums.getOrDefault("CHARM", 0));
    }

    private List<AiDecisionContext.Equipment> equipment(String campaignCharacterId, String characterId,
                                                       boolean mirror, Map<String, String> slotLabels,
                                                       Map<String, String> typeLabels) {
        String sql;
        Object[] args;
        String rowIdColumn;
        if (mirror) {
            rowIdColumn = "ci.source_character_item_id";
            sql = "select " + rowIdColumn + " as row_id, ci.equip_slot, ci.item_id, i.item_type, i.item_name, i.item_desc"
                    + " from public.t_campaign_character_item_snapshot ci"
                    + " left join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot is not null";
            args = new Object[] {campaignCharacterId, HELD};
        } else {
            rowIdColumn = "ci.character_item_id";
            sql = "select " + rowIdColumn + " as row_id, ci.equip_slot, ci.item_id, i.item_type, i.item_name, i.item_desc"
                    + " from public.t_character_item ci"
                    + " left join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is not null";
            args = new Object[] {characterId, HELD};
        }
        sql += " order by case ci.equip_slot when 'LEFT_HAND' then 1 when 'RIGHT_HAND' then 2 when 'HEAD' then 3"
                + " when 'BODY' then 4 when 'LEG' then 5 when 'BACKPACK' then 6 else 99 end,"
                + " i.item_name, " + rowIdColumn;
        List<AiDecisionContext.Equipment> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            String slot = rs.getString("equip_slot");
            String itemType = required(rs.getString("item_type"), "装备类型（itemId=" + rs.getString("item_id") + "）");
            list.add(new AiDecisionContext.Equipment(
                    required(rs.getString("row_id"), "装备持有行 ID"),
                    slot,
                    slotLabels.getOrDefault(slot, slot),
                    itemType,
                    typeLabels.getOrDefault(itemType, itemType),
                    required(rs.getString("item_name"), "装备名称（itemId=" + rs.getString("item_id") + "）"),
                    rs.getString("item_desc")));
        }, args);
        return List.copyOf(list);
    }

    private List<AiDecisionContext.Item> items(String campaignCharacterId, String characterId, boolean mirror) {
        String sql;
        Object[] args;
        String rowIdColumn;
        if (mirror) {
            rowIdColumn = "ci.source_character_item_id";
            sql = "select " + rowIdColumn + " as row_id, ci.quantity, ci.item_id, i.item_name, i.item_desc"
                    + " from public.t_campaign_character_item_snapshot ci"
                    + " left join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot is null";
            args = new Object[] {campaignCharacterId, HELD};
        } else {
            rowIdColumn = "ci.character_item_id";
            sql = "select " + rowIdColumn + " as row_id, ci.quantity, ci.item_id, i.item_name, i.item_desc"
                    + " from public.t_character_item ci"
                    + " left join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is null";
            args = new Object[] {characterId, HELD};
        }
        sql += " order by i.item_name, " + rowIdColumn;
        List<AiDecisionContext.Item> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            Integer quantity = rs.getObject("quantity", Integer.class);
            list.add(new AiDecisionContext.Item(
                    required(rs.getString("row_id"), "物品持有行 ID"),
                    required(rs.getString("item_name"), "物品名称（itemId=" + rs.getString("item_id") + "）"),
                    quantity == null ? 1 : quantity,
                    rs.getString("item_desc")));
        }, args);
        return List.copyOf(list);
    }

    private List<AiDecisionContext.Skill> skills(String campaignCharacterId, String characterId,
                                                 boolean mirror, Map<String, String> typeLabels) {
        String sql;
        Object[] args;
        String skillIdColumn;
        if (mirror) {
            skillIdColumn = "cs.skill_id";
            sql = "select " + skillIdColumn + ", s.skill_name, s.skill_type, s.skill_desc"
                    + " from public.t_campaign_character_skill_snapshot cs"
                    + " join public.t_skill s on s.skill_id = cs.skill_id"
                    + " where cs.campaign_character_id = ? and cs.status = ? and s.status = ?";
            args = new Object[] {campaignCharacterId, EQUIPPED, ENABLED};
        } else {
            skillIdColumn = "cs.skill_id";
            sql = "select " + skillIdColumn + ", s.skill_name, s.skill_type, s.skill_desc"
                    + " from public.t_character_skill cs"
                    + " join public.t_skill s on s.skill_id = cs.skill_id"
                    + " where cs.character_id = ? and cs.status = ? and s.status = ?";
            args = new Object[] {characterId, EQUIPPED, ENABLED};
        }
        sql += " order by s.skill_name, cs.skill_id";
        List<AiDecisionContext.Skill> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            String type = required(rs.getString("skill_type"), "技能类型（skillId=" + rs.getString("skill_id") + "）");
            list.add(new AiDecisionContext.Skill(
                    rs.getString("skill_id"),
                    required(rs.getString("skill_name"), "技能名称（skillId=" + rs.getString("skill_id") + "）"),
                    type,
                    typeLabels.getOrDefault(type, type),
                    rs.getString("skill_desc")));
        }, args);
        return List.copyOf(list);
    }

    private List<AiDecisionContext.Talent> talents(String campaignCharacterId, String characterId, boolean mirror) {
        String sql;
        Object[] args;
        if (mirror) {
            sql = "select t.talent_name, t.talent_desc"
                    + " from public.t_campaign_character_talent_snapshot ct"
                    + " join public.t_talent t on t.talent_id = ct.talent_id"
                    + " where ct.campaign_character_id = ? and ct.status = ? and t.status = ?"
                    + " order by t.talent_name, ct.talent_id";
            args = new Object[] {campaignCharacterId, EFFECTIVE, ENABLED};
        } else {
            sql = "select t.talent_name, t.talent_desc"
                    + " from public.t_character_talent ct"
                    + " join public.t_talent t on t.talent_id = ct.talent_id"
                    + " where ct.character_id = ? and ct.status = ? and t.status = ?"
                    + " order by t.talent_name, ct.talent_id";
            args = new Object[] {characterId, EFFECTIVE, ENABLED};
        }
        List<AiDecisionContext.Talent> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            list.add(new AiDecisionContext.Talent(
                    required(rs.getString("talent_name"), "天赋名称"),
                    rs.getString("talent_desc")));
        }, args);
        return List.copyOf(list);
    }

    private List<AiDecisionContext.Buff> buffs(String campaignId, String campaignCharacterId,
                                              Map<String, String> categoryLabels) {
        List<AiDecisionContext.Buff> list = new ArrayList<>();
        jdbc.query(
                "select b.buff_id, b.remaining_rounds, bf.buff_name, bf.buff_category, bf.buff_desc, bf.effect_desc"
                        + " from public.t_campaign_buff b"
                        + " left join public.t_buff bf on bf.buff_id = b.buff_id"
                        + " where b.campaign_id = ? and b.target_type = ? and b.target_id = ?"
                        + "   and b.remaining_rounds <> 0"
                        + " order by b.created_at, b.campaign_buff_id",
                rs -> {
                    String buffId = rs.getString("buff_id");
                    String name = required(rs.getString("buff_name"), "增减益名称（buffId=" + buffId + "）");
                    String category = required(rs.getString("buff_category"), "增减益类别（buffId=" + buffId + "）");
                    String desc = rs.getString("buff_desc");
                    if (desc == null || desc.isBlank()) {
                        desc = rs.getString("effect_desc");
                    }
                    Integer remaining = rs.getObject("remaining_rounds", Integer.class);
                    list.add(new AiDecisionContext.Buff(name, category,
                            categoryLabels.getOrDefault(category, category),
                            remaining == null ? 0 : remaining, desc));
                },
                campaignId, CampaignBuffTypes.CHARACTER, campaignCharacterId);
        return List.copyOf(list);
    }

    /** 只读一次字典标签（槽位 / 物品类型 / 技能类型 / 增减益类别）。 */
    private Map<String, Map<String, String>> dictionaryLabels() {
        Map<String, Map<String, String>> labels = new LinkedHashMap<>();
        jdbc.query(
                "select dict_type, item_code, item_label from public.t_dict_item"
                        + " where status = 1 and dict_type in ('EQUIP_SLOT', 'ITEM_TYPE', 'SKILL_TYPE', 'BUFF_CATEGORY')",
                rs -> {
                    labels.computeIfAbsent(rs.getString("dict_type"), k -> new LinkedHashMap<>())
                            .put(rs.getString("item_code"), rs.getString("item_label"));
                });
        return labels;
    }

    private static String required(String value, String label) {
        if (value == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 请求上下文缺失：" + label);
        }
        return value;
    }
}
