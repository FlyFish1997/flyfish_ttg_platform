package com.flyfish.prd.dialogue;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 对话读端点的传输对象（批次 146 / 待办 D150）。
 *
 * <p>字段顺序与项数是**契约里钉死的**（前端对话面板直接按这些名字取），
 * 不要为了「复用」去改字段或合并形状。
 *
 * <p>名字（{@code speakerName} / {@code listenerName}）是**派生展示字段**：本表不冗余名字，
 * 服务层用一次 {@code in (...)} 批量补（{@code CampaignCharacterNames}）。
 * 卡被物理删掉这种脏数据下名字为 {@code null}，界面显示 id，读端点不 500。
 */
public final class CampaignDialogueDtos {

    private CampaignDialogueDtos() {
    }

    /**
     * 一句对话（{@code GET /api/campaigns/{campaignId}/dialogues} 的元素）。
     *
     * <ul>
     *   <li>{@code listenerCampaignCharacterId} / {@code listenerName} 为 {@code null} = <b>自言自语</b>；</li>
     *   <li>{@code heardCampaignCharacterIds} = 这一句被谁听见了（收听明细表的听者 id，升序，
     *       不含说话者本人）；{@code heardCount} = 它的条数（冗余列与明细同源，读的是明细）；</li>
     *   <li>只给 id 不给名字：听者可能是十几个，逐个补名会把返回体放大一倍，
     *       而界面在对话面板里通常只显示「N 人听见」。</li>
     * </ul>
     */
    public record CampaignDialogueView(
            String dialogueId,
            String campaignId,
            Integer roundNo,
            String actionId,
            String speakerCampaignCharacterId,
            String speakerName,
            String listenerCampaignCharacterId,
            String listenerName,
            String sayText,
            Integer heardCount,
            List<String> heardCampaignCharacterIds,
            LocalDateTime createdAt) {
    }
}
