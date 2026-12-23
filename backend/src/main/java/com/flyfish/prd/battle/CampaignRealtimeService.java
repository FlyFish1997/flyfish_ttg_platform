package com.flyfish.prd.battle;

import com.flyfish.prd.campaign.CampaignVisibilityGuard;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dialogue.CampaignDialogueAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 战役实时动作事件服务（2026-12-23）。
 *
 * <p>写侧：{@code BattleService} 在动作成功后调用 {@link #publishActionAfterCommit}，
 * 由 {@link CampaignRealtimeHub} 在事务提交后保存。
 *
 * <p>读侧：{@code GET /api/campaigns/{campaignId}/realtime}。
 * 只有战役可见者（店家 / 在团成员）能订阅；每一批返回前都按操作者名下角色过滤
 * {@code SAY} 事件——不在说话者 / 对话对象 / 听者之列的玩家既看不到气泡，也收不到这句对话的动画事件。
 * 其余动作（移动、攻击、技能、物品、赠予、探索、结束回合）全员可见，所有参与者一起播放。
 */
@Service
public class CampaignRealtimeService {

    private final CampaignRealtimeHub hub;
    private final CampaignVisibilityGuard visibilityGuard;
    private final CampaignDialogueAccess dialogueAccess;

    public CampaignRealtimeService(CampaignRealtimeHub hub, CampaignVisibilityGuard visibilityGuard,
                                   CampaignDialogueAccess dialogueAccess) {
        this.hub = hub;
        this.visibilityGuard = visibilityGuard;
        this.dialogueAccess = dialogueAccess;
    }

    /** 动作成功后登记事件；真正追加在事务提交之后。 */
    public void publishActionAfterCommit(String campaignId, BattleDtos.BattleActionView action,
                                         String mapId, List<com.flyfish.prd.movement.MovementDtos.PathCell> movePath,
                                         String originClientId) {
        if (campaignId == null || action == null) {
            return;
        }
        String type = BattleActionTypes.SAY.equals(action.actionType()) ? "SAY" : "ACTION";
        hub.publishAfterCommit(campaignId, new CampaignRealtimeHub.Draft(
                type, action, movePath, mapId, blankToNull(originClientId), System.currentTimeMillis()));
    }

    /**
     * 拉取 {@code afterSeq} 之后的事件。
     *
     * <p>{@code afterSeq == null}：只返回当前基线 {@code latestSeq} 与空数组（进桌面时先对齐游标，不重播旧动画）。
     * {@code afterSeq > latestSeq}（后端重启后内存序号归零）：返回更小的 latestSeq 与空数组，客户端据此重置游标。
     */
    @Transactional(readOnly = true)
    public CampaignRealtimeDtos.RealtimePollView poll(String campaignId, String viewerId, Long afterSeq) {
        visibilityGuard.requireReadable(campaignId, viewerId, "只能查看自己参与的战役的实时动作事件");
        if (afterSeq != null && afterSeq < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "afterSeq 必须 ≥ 0，收到 " + afterSeq);
        }
        List<CampaignRealtimeHub.StoredEvent> all = hub.snapshot(campaignId);
        long latestSeq = all.isEmpty() ? 0L : all.get(all.size() - 1).seq();
        if (afterSeq == null || afterSeq >= latestSeq) {
            return new CampaignRealtimeDtos.RealtimePollView(latestSeq, List.of());
        }
        List<CampaignRealtimeHub.StoredEvent> pending = new ArrayList<>();
        Set<String> sayActionIds = new LinkedHashSet<>();
        for (CampaignRealtimeHub.StoredEvent event : all) {
            if (event.seq() <= afterSeq) {
                continue;
            }
            pending.add(event);
            if ("SAY".equals(event.type()) && event.action() != null && event.action().actionId() != null) {
                sayActionIds.add(event.action().actionId());
            }
        }
        Set<String> visibleSayActionIds = sayActionIds.isEmpty()
                ? Set.of()
                : dialogueAccess.visibleSayActionIds(campaignId, viewerId, sayActionIds);
        List<CampaignRealtimeDtos.RealtimeEventView> views = new ArrayList<>();
        for (CampaignRealtimeHub.StoredEvent event : pending) {
            if ("SAY".equals(event.type())
                    && (event.action() == null || !visibleSayActionIds.contains(event.action().actionId()))) {
                continue;
            }
            List<CampaignRealtimeDtos.MoveStepView> movePath = event.movePath().stream()
                    .map(cell -> new CampaignRealtimeDtos.MoveStepView(cell.rowNo(), cell.colNo()))
                    .toList();
            views.add(new CampaignRealtimeDtos.RealtimeEventView(
                    event.seq(), event.type(), event.action(), movePath, event.mapId(),
                    event.originClientId(), event.occurredAt()));
        }
        return new CampaignRealtimeDtos.RealtimePollView(latestSeq, views);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
