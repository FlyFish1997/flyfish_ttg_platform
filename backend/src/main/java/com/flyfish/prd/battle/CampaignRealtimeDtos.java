package com.flyfish.prd.battle;

import java.util.List;

/**
 * 战役桌面的多端实时动画事件（2026-12-23 用户需求）。
 *
 * <p>桌面上的其他参与者通过轮询 {@code GET /api/campaigns/{campaignId}/realtime?afterSeq=}
 * 拿到「提交方刚播放过的同一份即时回执」，在本机按同一条表演链路重放：
 * 骰子动画 → 动作反馈 → 移动动画 → 刷新桌面真值。
 *
 * <p>事件只保存在后端内存中（单实例）；它只是「通知其他端去播一遍」的瞬时消息，
 * 不是新的业务真源——任何状态仍以 {@code /board}、{@code /actions} 等既有读口为准。
 */
public final class CampaignRealtimeDtos {

    private CampaignRealtimeDtos() {
    }

    /** 一个动作事件：即时的 {@link BattleDtos.BattleActionView} + 移动路径（仅 MOVE）。 */
    public record RealtimeEventView(
            long seq,
            String type,
            BattleDtos.BattleActionView action,
            List<MoveStepView> movePath,
            String mapId,
            String originClientId,
            long occurredAt) {
    }

    /** 移动路径的一格（与请求里的 pathCells 同形；不含起点、含终点）。 */
    public record MoveStepView(Integer rowNo, Integer colNo) {
    }

    /**
     * 轮询响应。
     *
     * @param latestSeq 本战役当前最新事件序号；没有事件时为 0
     * @param events    序号大于 {@code afterSeq} 的事件（首次不带 afterSeq 时为空数组，只取基线）
     */
    public record RealtimePollView(long latestSeq, List<RealtimeEventView> events) {
    }
}
