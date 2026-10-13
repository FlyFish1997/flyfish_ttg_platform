package com.flyfish.prd.battle;

/**
 * 战斗状态码值（字典 {@code BATTLE_STATUS}）：**只有两态**——进行中 / 已结束。
 *
 * 「谁先手」**不在这里**：先手是「对人算出来的名次」，记在参战者的 `initiative_order` 上
 * （[`表设计总览.md`](../../../../../../../../../docs/表设计总览.md) 决策 33）。
 */
public final class BattleStatuses {

    public static final String ONGOING = "ONGOING";
    public static final String FINISHED = "FINISHED";

    private BattleStatuses() {
    }
}
