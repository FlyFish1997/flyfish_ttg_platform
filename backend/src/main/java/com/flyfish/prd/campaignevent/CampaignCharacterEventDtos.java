package com.flyfish.prd.campaignevent;

import java.time.LocalDateTime;

/**
 * 角色事件读端点的传输对象（批次 146 / 待办 D150）。
 *
 * <p>形状与 {@code CampaignDialogueDtos} 同一条纪律：字段名与项数是契约钉死的，
 * 不要为了复用去合并；名字是派生展示字段（服务层一次批量补）。
 *
 * <p>{@code characterRole} 取字典 {@code CAMPAIGN_EVENT_ROLE}
 * （{@code ACTOR} 发起 / {@code AFFECTED} 被波及），前端据此分色显示。
 */
public final class CampaignCharacterEventDtos {

    private CampaignCharacterEventDtos() {
    }

    /**
     * 一条角色事件。
     *
     * <ul>
     *   <li>{@code campaignCharacterId} / {@code characterName}：<b>事件归属的人</b>；</li>
     *   <li>{@code counterpartCampaignCharacterId} / {@code counterpartName}：<b>对端</b>
     *       （发起 → 目标、被波及 → 行动者），没有对端时都为 {@code null}
     *       （例如移动、结束回合、自言自语）；</li>
     *   <li>{@code healthBefore} / {@code healthAfter}：<b>只有被波及事件有值</b>——
     *       发起者自己的生命不变，他若掉血会另有一条被波及事件；</li>
     *   <li>{@code effectText}：中文影响说明，<b>不含角色名</b>（名字由本视图的两个名字字段给，
     *       文本里再写一遍会在改名后变成谎话）。</li>
     * </ul>
     */
    public record CampaignCharacterEventView(
            String campaignEventId,
            String campaignId,
            Integer roundNo,
            String actionId,
            String actionType,
            String characterRole,
            String campaignCharacterId,
            String characterName,
            String counterpartCampaignCharacterId,
            String counterpartName,
            Integer healthBefore,
            Integer healthAfter,
            String effectText,
            LocalDateTime createdAt) {
    }
}
