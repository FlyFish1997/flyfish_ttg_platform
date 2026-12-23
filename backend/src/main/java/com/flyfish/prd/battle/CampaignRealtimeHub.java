package com.flyfish.prd.battle;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 战役动作事件的进程内广播存储（2026-12-23 用户需求）：多端桌面实时播放同一段动画。
 *
 * <p>事件在业务事务 <b>afterCommit</b> 之后才写入——回滚的动作不会留下动画事件，
 * 其他端也不会因为看到未提交的状态而先播后撤。没有事务同步时立即写入（便于纯单元测试）。
 *
 * <p>每个战役只保留最近 {@value #MAX_EVENTS_PER_CAMPAIGN} 条：动画是瞬时演出，
 * 离线很久的客户端重连只应拉一次最新真值，不必补播几分钟前的旧动作。
 */
@Component
public class CampaignRealtimeHub {

    private static final int MAX_EVENTS_PER_CAMPAIGN = 200;

    private final AtomicLong sequence = new AtomicLong(0);
    private final Map<String, Deque<StoredEvent>> eventsByCampaign = new ConcurrentHashMap<>();

    /** 一条已发布事件（序号在发布时分配）。 */
    public record StoredEvent(long seq, String campaignId, String type, BattleDtos.BattleActionView action,
                              List<com.flyfish.prd.movement.MovementDtos.PathCell> movePath, String mapId,
                              String originClientId, long occurredAt) {
    }

    /** 待发布事件的内容（序号与入库时机由本类决定）。 */
    public record Draft(String type, BattleDtos.BattleActionView action,
                        List<com.flyfish.prd.movement.MovementDtos.PathCell> movePath, String mapId,
                        String originClientId, long occurredAt) {
    }

    /** 在事务提交后追加事件；当前没有事务同步时立即追加。 */
    public void publishAfterCommit(String campaignId, Draft draft) {
        if (campaignId == null || draft == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    append(campaignId, draft);
                }
            });
        } else {
            append(campaignId, draft);
        }
    }

    private void append(String campaignId, Draft draft) {
        Deque<StoredEvent> deque = eventsByCampaign.computeIfAbsent(campaignId, key -> new ArrayDeque<>());
        long seq = sequence.incrementAndGet();
        StoredEvent stored = new StoredEvent(seq, campaignId, draft.type(), draft.action(),
                draft.movePath() == null ? List.of() : List.copyOf(draft.movePath()),
                draft.mapId(), draft.originClientId(), draft.occurredAt());
        synchronized (deque) {
            deque.addLast(stored);
            while (deque.size() > MAX_EVENTS_PER_CAMPAIGN) {
                deque.removeFirst();
            }
        }
    }

    /** 当前战役事件快照（按序号升序）。 */
    public List<StoredEvent> snapshot(String campaignId) {
        Deque<StoredEvent> deque = eventsByCampaign.get(campaignId);
        if (deque == null) {
            return List.of();
        }
        synchronized (deque) {
            return new ArrayList<>(deque);
        }
    }

    /** 本战役当前最新序号；没有事件时为 0。 */
    public long latestSeq(String campaignId) {
        Deque<StoredEvent> deque = eventsByCampaign.get(campaignId);
        if (deque == null) {
            return 0L;
        }
        synchronized (deque) {
            StoredEvent last = deque.peekLast();
            return last == null ? 0L : last.seq();
        }
    }

    /** 清空某战役的实时事件（仅测试用：每个用例独立且同一 JVM 内数据库共享）。 */
    public void clearCampaign(String campaignId) {
        if (campaignId != null) {
            eventsByCampaign.remove(campaignId);
        }
    }
}
