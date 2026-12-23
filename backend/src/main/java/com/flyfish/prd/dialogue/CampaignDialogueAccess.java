package com.flyfish.prd.dialogue;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 战役对话的「谁有资格看」唯一判定（2026-12-23 用户口径）。
 *
 * <p>规则：一句对话只属于三类人名下的角色——
 * <ul>
 *   <li>说话者；</li>
 *   <li>对话对象（{@code listener_campaign_character_id}，可为空）；</li>
 *   <li>收听明细 {@code T_CAMPAIGN_DIALOGUE_HEARD} 里的听者。</li>
 * </ul>
 * 「名下」按角色卡的真实归属 {@code T_CHARACTER.user_id = 操作者} 判定，与
 * {@code CampaignCharacterService#listMine} 同一口径。店家只因为拥有自己的 NPC 卡而有资格；
 * 管理员、其他在团玩家都不能越权看到不属于自己角色的对话。
 *
 * <p>本类只回答「能不能看」，不负责记录写入，也不依赖 {@code BattleService}。
 */
@Component
public class CampaignDialogueAccess {

    private final JdbcTemplate jdbc;

    public CampaignDialogueAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 操作者在这个战役名下（{@code T_CHARACTER.user_id = viewerId}）的全部战役角色卡 id。 */
    public Set<String> ownedCampaignCharacterIds(String campaignId, String viewerId) {
        if (campaignId == null || viewerId == null || viewerId.isBlank()) {
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.queryForList(
                "select cc.campaign_character_id from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and c.user_id = ?",
                String.class, campaignId, viewerId));
    }

    /**
     * 一批 SAY 行动里，操作者有资格看到的那些行动 id。
     *
     * <p>一次查询取对话、一次查询取收听明细；不做逐条 N+1。
     */
    public Set<String> visibleSayActionIds(String campaignId, String viewerId, Collection<String> actionIds) {
        if (campaignId == null || viewerId == null || actionIds == null || actionIds.isEmpty()) {
            return Set.of();
        }
        Set<String> requested = new LinkedHashSet<>();
        for (String id : actionIds) {
            if (id != null && !id.isBlank()) {
                requested.add(id);
            }
        }
        if (requested.isEmpty()) {
            return Set.of();
        }
        Set<String> owned = ownedCampaignCharacterIds(campaignId, viewerId);
        if (owned.isEmpty()) {
            return Set.of();
        }
        String actionPlaceholders = String.join(",", java.util.Collections.nCopies(requested.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(campaignId);
        args.addAll(requested);
        List<DialogueRef> dialogues = jdbc.query(
                "select d.dialogue_id, d.action_id, d.speaker_campaign_character_id,"
                        + " d.listener_campaign_character_id"
                        + " from public.t_campaign_dialogue d"
                        + " where d.campaign_id = ? and d.action_id in (" + actionPlaceholders + ")",
                (rs, i) -> new DialogueRef(rs.getString("dialogue_id"), rs.getString("action_id"),
                        rs.getString("speaker_campaign_character_id"),
                        rs.getString("listener_campaign_character_id")),
                args.toArray());
        if (dialogues.isEmpty()) {
            return Set.of();
        }
        List<String> dialogueIds = new ArrayList<>(dialogues.size());
        for (DialogueRef dialogue : dialogues) {
            dialogueIds.add(dialogue.dialogueId());
        }
        Map<String, Set<String>> hearersByDialogue = new HashMap<>();
        String dialoguePlaceholders = String.join(",", java.util.Collections.nCopies(dialogueIds.size(), "?"));
        jdbc.query("select h.dialogue_id, h.hearer_campaign_character_id"
                        + " from public.t_campaign_dialogue_heard h"
                        + " where h.dialogue_id in (" + dialoguePlaceholders + ")",
                rs -> {
                    String dialogueId = rs.getString("dialogue_id");
                    String hearerId = rs.getString("hearer_campaign_character_id");
                    if (dialogueId != null && hearerId != null) {
                        hearersByDialogue.computeIfAbsent(dialogueId, key -> new HashSet<>()).add(hearerId);
                    }
                }, dialogueIds.toArray());
        Set<String> visible = new LinkedHashSet<>();
        for (DialogueRef dialogue : dialogues) {
            boolean involved = owned.contains(dialogue.speakerCampaignCharacterId())
                    || owned.contains(dialogue.listenerCampaignCharacterId());
            if (!involved) {
                Set<String> hearers = hearersByDialogue.get(dialogue.dialogueId());
                if (hearers != null) {
                    for (String hearer : hearers) {
                        if (owned.contains(hearer)) {
                            involved = true;
                            break;
                        }
                    }
                }
            }
            if (involved) {
                visible.add(dialogue.actionId());
            }
        }
        return visible;
    }

    private record DialogueRef(String dialogueId, String actionId, String speakerCampaignCharacterId,
                               String listenerCampaignCharacterId) {
    }
}
