package com.flyfish.prd.ai.decision;

/** 单次 AI 回合循环的取消令牌（进程内单飞）；volatile 便于在途 HTTP 返回后立即看到取消。 */
public final class AiDecisionLoopToken {
    private volatile boolean cancelled;

    public boolean isCancelled() {
        return cancelled;
    }

    public void cancel() {
        this.cancelled = true;
    }
}
