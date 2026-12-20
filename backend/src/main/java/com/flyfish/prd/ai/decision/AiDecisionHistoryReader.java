package com.flyfish.prd.ai.decision;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 决策协议 v2.0 的 {@code history} 渲染（PRD-05）。
 *
 * <p>范围固定为包含当前回合在内的最近 5 个回合（当前回合数不足 5 时取已有全部回合）：
 * <ul>
 *   <li>行动：自己发起的 {@code T_CAMPAIGN_ACTION} 行 + {@code T_CAMPAIGN_CHARACTER_EVENT} 中自己为 AFFECTED 的行；</li>
 *   <li>对话：{@code T_CAMPAIGN_DIALOGUE} 中自己为说话者或对象 + {@code T_CAMPAIGN_DIALOGUE_HEARD} 中听者为自己的对话。</li>
 * </ul>
 * 行动记录按回合升序、同回合按发生时间与行动 ID 稳定排序；文本由 PRD 用行动结果字段翻译为一行中文。
 */
@Component
public class AiDecisionHistoryReader {

    private static final int WINDOW_ROUNDS = 5;
    private final JdbcTemplate jdbc;

    public AiDecisionHistoryReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public AiDecisionContext.History read(String campaignId, String campaignCharacterId, int currentRound) {
        int fromRound = Math.max(1, currentRound - WINDOW_ROUNDS + 1);
        List<AiDecisionContext.HistoryAction> actions = actions(campaignId, campaignCharacterId, fromRound, currentRound);
        List<AiDecisionContext.HistoryDialogue> dialogues = dialogues(campaignId, campaignCharacterId, fromRound, currentRound);
        return new AiDecisionContext.History(actions, dialogues);
    }

    // ==================== 行动 ====================

    private record ActionRow(String actionId, Integer roundNo, String actionType, String actorId, String targetId,
                             String itemId, String skillId, Integer toRowNo, Integer toColNo,
                             Integer staminaCost, Integer isHit, Integer damageValue,
                             Integer healthBefore, Integer healthAfter, String sayText,
                             LocalDateTime createdAt, String actorEventText) {
    }

    private record AffectedRow(String actionId, Integer roundNo, String actionType, String counterpartId,
                               String healthBefore, String healthAfter, String effectText,
                               LocalDateTime createdAt) {
    }

    private record TimedText(Integer roundNo, LocalDateTime at, String actionId, int kindOrder, String text) {
    }

    private List<AiDecisionContext.HistoryAction> actions(String campaignId, String campaignCharacterId,
                                                           int fromRound, int currentRound) {
        List<ActionRow> own = jdbc.query(
                "select a.action_id, a.round_no, a.action_type, a.actor_campaign_character_id,"
                        + " a.target_campaign_character_id, a.item_id, a.skill_id, a.to_row_no, a.to_col_no,"
                        + " a.stamina_cost, a.is_hit, a.damage_value, a.health_before, a.health_after,"
                        + " a.say_text, a.created_at,"
                        + " (select e.effect_text from public.t_campaign_character_event e"
                        + "   where e.action_id = a.action_id and e.character_role = 'ACTOR'"
                        + "     and e.campaign_character_id = a.actor_campaign_character_id) as actor_event_text"
                        + " from public.t_campaign_action a"
                        + " where a.campaign_id = ? and a.actor_campaign_character_id = ?"
                        + "   and a.round_no between ? and ?"
                        + " order by a.round_no, a.created_at, a.action_id",
                (rs, rowNum) -> new ActionRow(
                        rs.getString("action_id"), rs.getObject("round_no", Integer.class),
                        rs.getString("action_type"), rs.getString("actor_campaign_character_id"),
                        rs.getString("target_campaign_character_id"), rs.getString("item_id"),
                        rs.getString("skill_id"), rs.getObject("to_row_no", Integer.class),
                        rs.getObject("to_col_no", Integer.class), rs.getObject("stamina_cost", Integer.class),
                        rs.getObject("is_hit", Integer.class), rs.getObject("damage_value", Integer.class),
                        rs.getObject("health_before", Integer.class), rs.getObject("health_after", Integer.class),
                        rs.getString("say_text"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getString("actor_event_text")),
                campaignId, campaignCharacterId, fromRound, currentRound);
        List<AffectedRow> affected = jdbc.query(
                "select e.action_id, e.round_no, e.action_type, e.counterpart_campaign_character_id,"
                        + " e.health_before, e.health_after, e.effect_text, e.created_at"
                        + " from public.t_campaign_character_event e"
                        + " where e.campaign_id = ? and e.campaign_character_id = ? and e.character_role = 'AFFECTED'"
                        + "   and e.round_no between ? and ?"
                        + " order by e.round_no, e.created_at, e.action_id",
                (rs, rowNum) -> new AffectedRow(
                        rs.getString("action_id"), rs.getObject("round_no", Integer.class),
                        rs.getString("action_type"), rs.getString("counterpart_campaign_character_id"),
                        rs.getObject("health_before") == null ? null : rs.getString("health_before"),
                        rs.getObject("health_after") == null ? null : rs.getString("health_after"),
                        rs.getString("effect_text"), rs.getObject("created_at", LocalDateTime.class)),
                campaignId, campaignCharacterId, fromRound, currentRound);
        if (own.isEmpty() && affected.isEmpty()) {
            return List.of();
        }
        Set<String> characterIds = new LinkedHashSet<>();
        Set<String> itemIds = new LinkedHashSet<>();
        Set<String> skillIds = new LinkedHashSet<>();
        for (ActionRow row : own) {
            add(characterIds, row.actorId());
            add(characterIds, row.targetId());
            add(itemIds, row.itemId());
            add(skillIds, row.skillId());
        }
        for (AffectedRow row : affected) {
            add(characterIds, row.counterpartId());
        }
        add(characterIds, campaignCharacterId);
        Map<String, String> names = characterNames(characterIds);
        Map<String, String> itemNames = definitionNames("t_item", "item_id", "item_name", itemIds);
        Map<String, String> skillNames = definitionNames("t_skill", "skill_id", "skill_name", skillIds);

        List<TimedText> lines = new ArrayList<>();
        for (ActionRow row : own) {
            lines.add(new TimedText(row.roundNo() == null ? currentRound : row.roundNo(), row.createdAt(),
                    row.actionId(), 0, renderOwn(row, names, itemNames, skillNames)));
        }
        for (AffectedRow row : affected) {
            String counterpart = nameOf(names, row.counterpartId());
            String selfName = nameOf(names, campaignCharacterId);
            String effect = row.effectText() == null || row.effectText().isBlank()
                    ? "受到影响" : oneLine(row.effectText());
            lines.add(new TimedText(row.roundNo() == null ? currentRound : row.roundNo(), row.createdAt(),
                    row.actionId(), 1,
                    "第" + (row.roundNo() == null ? currentRound : row.roundNo()) + "回合，" + counterpart
                            + "发起" + actionLabel(row.actionType()) + "，波及" + selfName + "：" + effect));
        }
        lines.sort(Comparator.comparing(TimedText::roundNo)
                .thenComparing(TimedText::at, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TimedText::actionId, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(TimedText::kindOrder));
        List<AiDecisionContext.HistoryAction> result = new ArrayList<>(lines.size());
        for (TimedText line : lines) {
            result.add(new AiDecisionContext.HistoryAction(line.roundNo(), line.text()));
        }
        return List.copyOf(result);
    }

    private String renderOwn(ActionRow a, Map<String, String> names, Map<String, String> itemNames,
                             Map<String, String> skillNames) {
        String actor = nameOf(names, a.actorId());
        String target = nameOf(names, a.targetId());
        String prefix = "第" + (a.roundNo() == null ? 0 : a.roundNo()) + "回合，" + actor;
        String type = a.actionType() == null ? "" : a.actionType();
        return switch (type) {
            case "MOVE" -> prefix + "移动到 (" + a.toRowNo() + ", " + a.toColNo() + ")，消耗体力 "
                    + (a.staminaCost() == null ? 0 : a.staminaCost());
            case "WEAPON_DAMAGE" -> {
                String weapon = a.itemId() == null || a.itemId().isBlank() ? null : itemNames.get(a.itemId());
                yield prefix + (weapon == null ? "空手攻击" : "使用" + weapon + "攻击") + target + "：" + attackResult(a);
            }
            case "SKILL_DAMAGE", "SKILL_CAST" -> {
                String skill = a.skillId() == null || a.skillId().isBlank() ? "未知技能" : skillNames.getOrDefault(a.skillId(), "未知技能");
                String verb = "SKILL_DAMAGE".equals(type) ? "使用" + skill + "攻击" : "施放" + skill + "对";
                yield prefix + verb + target + "：" + attackResult(a);
            }
            case "ITEM_USE" -> {
                String item = a.itemId() == null || a.itemId().isBlank() ? "未知物品" : itemNames.getOrDefault(a.itemId(), "未知物品");
                yield prefix + "使用" + item + "对" + target + "：" + healResult(a.healthBefore(), a.healthAfter());
            }
            case "SAY" -> {
                String say = oneLine(a.sayText() == null ? "" : a.sayText());
                yield prefix + (a.targetId() == null || a.targetId().isBlank()
                        ? "自言自语：“" + say + "”" : "对" + target + "说：“" + say + "”");
            }
            case "GIVE_ITEM" -> {
                String item = a.itemId() == null || a.itemId().isBlank() ? "物品" : itemNames.getOrDefault(a.itemId(), "物品");
                String extra = giftText(a.actorEventText(), item);
                yield prefix + "向" + target + "赠予了" + extra;
            }
            case "EXPLORE" -> prefix + "探索了地图";
            case "END_TURN" -> prefix + "结束了回合";
            case "TRANSFER_CHAPTER" -> prefix + "跨章节换位";
            default -> prefix + "进行了" + actionLabel(type) + (a.targetId() == null ? "" : "，对象：" + target);
        };
    }

    /** 命中、伤害与生命前后值。 */
    private static String attackResult(ActionRow a) {
        String hp = hpSuffix(a.healthBefore(), a.healthAfter());
        if (a.isHit() != null && a.isHit() == 0) {
            return "未命中" + hp;
        }
        if (a.damageValue() != null) {
            return "命中，造成 " + a.damageValue() + " 点伤害" + hp;
        }
        if (a.isHit() != null && a.isHit() == 1) {
            return "命中" + hp;
        }
        if (a.healthBefore() != null || a.healthAfter() != null) {
            return "已结算" + hp;
        }
        return "已生效";
    }

    private static String healResult(Integer before, Integer after) {
        if (before != null && after != null && after > before) {
            return "恢复 " + (after - before) + " 点生命" + hpSuffix(before, after);
        }
        if (before != null || after != null) {
            return "生命值 " + before + " → " + after;
        }
        return "已使用";
    }

    private static String hpSuffix(Integer before, Integer after) {
        if (before == null && after == null) {
            return "";
        }
        return "（目标生命 " + before + " → " + after + "）";
    }

    private static String giftText(String eventText, String itemName) {
        if (eventText != null && eventText.contains("：")) {
            String detail = eventText.substring(eventText.indexOf('：') + 1).trim();
            if (!detail.isEmpty()) {
                return detail;
            }
        }
        // 旧事件只记了通用文案；不可堆叠物品的赠予数量恒为 1，可堆叠物品若历史未记数量则不臆造。
        return itemName;
    }

    private static String actionLabel(String actionType) {
        if (actionType == null) {
            return "行动";
        }
        return switch (actionType) {
            case "MOVE" -> "移动";
            case "WEAPON_DAMAGE" -> "武器攻击";
            case "SKILL_DAMAGE" -> "技能伤害";
            case "SKILL_CAST" -> "施放技能";
            case "ITEM_USE" -> "使用物品";
            case "SAY" -> "对话";
            case "EXPLORE" -> "探索";
            case "GIVE_ITEM" -> "赠予物品";
            case "END_TURN" -> "结束回合";
            case "TRANSFER_CHAPTER" -> "跨章节换位";
            default -> actionType;
        };
    }

    // ==================== 对话 ====================

    private record DialogueRow(String dialogueId, Integer roundNo, String speakerId, String listenerId,
                               String sayText, LocalDateTime createdAt) {
    }

    private List<AiDecisionContext.HistoryDialogue> dialogues(String campaignId, String campaignCharacterId,
                                                               int fromRound, int currentRound) {
        List<DialogueRow> rows = jdbc.query(
                "select d.dialogue_id, d.round_no, d.speaker_campaign_character_id,"
                        + " d.listener_campaign_character_id, d.say_text, d.created_at"
                        + " from public.t_campaign_dialogue d"
                        + " where d.campaign_id = ? and d.round_no between ? and ?"
                        + "   and (d.speaker_campaign_character_id = ? or d.listener_campaign_character_id = ?"
                        + "        or exists (select 1 from public.t_campaign_dialogue_heard h"
                        + "          where h.dialogue_id = d.dialogue_id and h.campaign_id = ?"
                        + "            and h.hearer_campaign_character_id = ?))"
                        + " order by d.round_no, d.created_at, d.dialogue_id",
                (rs, rowNum) -> new DialogueRow(
                        rs.getString("dialogue_id"), rs.getObject("round_no", Integer.class),
                        rs.getString("speaker_campaign_character_id"),
                        rs.getString("listener_campaign_character_id"), rs.getString("say_text"),
                        rs.getObject("created_at", LocalDateTime.class)),
                campaignId, fromRound, currentRound, campaignCharacterId, campaignCharacterId,
                campaignId, campaignCharacterId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (DialogueRow row : rows) {
            add(ids, row.speakerId());
            add(ids, row.listenerId());
        }
        Map<String, String> names = characterNames(ids);
        List<AiDecisionContext.HistoryDialogue> result = new ArrayList<>(rows.size());
        for (DialogueRow row : rows) {
            String speaker = nameOf(names, row.speakerId());
            String say = oneLine(row.sayText() == null ? "" : row.sayText());
            String text;
            if (row.listenerId() == null || row.listenerId().isBlank()) {
                text = "第" + row.roundNo() + "回合，" + speaker + "自言自语：“" + say + "”";
            } else {
                text = "第" + row.roundNo() + "回合，" + speaker + "对" + nameOf(names, row.listenerId())
                        + "说：“" + say + "”";
            }
            result.add(new AiDecisionContext.HistoryDialogue(row.roundNo() == null ? currentRound : row.roundNo(), text));
        }
        return List.copyOf(result);
    }

    // ==================== 名字工具 ====================

    private Map<String, String> characterNames(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        Map<String, String> names = new HashMap<>();
        jdbc.query(
                "select cc.campaign_character_id, s.character_name as snapshot_name, c.character_name as actual_name"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.campaign_character_id = cc.campaign_character_id and s.status = 'ENABLED'"
                        + " where cc.campaign_character_id in (" + placeholders + ")",
                rs -> {
                    String name = rs.getString("snapshot_name");
                    if (name == null || name.isBlank()) {
                        name = rs.getString("actual_name");
                    }
                    names.put(rs.getString("campaign_character_id"), name);
                }, ids.toArray());
        return names;
    }

    private Map<String, String> definitionNames(String table, String idColumn, String nameColumn,
                                                 Set<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        Map<String, String> names = new HashMap<>();
        jdbc.query("select " + idColumn + ", " + nameColumn + " from public." + table
                        + " where " + idColumn + " in (" + placeholders + ")",
                rs -> {
                    names.put(rs.getString(1), rs.getString(2));
                }, ids.toArray());
        return names;
    }

    private static String nameOf(Map<String, String> names, String id) {
        if (id == null || id.isBlank()) {
            return "未知角色";
        }
        String name = names.get(id);
        return name == null || name.isBlank() ? "未知角色" : name;
    }

    private static void add(Set<String> set, String value) {
        if (value != null && !value.isBlank()) {
            set.add(value);
        }
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replace("\r", " ").replace("\n", " ");
    }
}
