package com.flyfish.prd.campaign;

import java.util.List;

/**
 * 战役状态码值，对应字典 {@code CAMPAIGN_STATUS}。
 *
 * 与 {@code ContentStatuses} / {@code ShelfStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 *
 * 状态图（{@code docs/业务规则契约.md} §3.2）：
 * {@code 筹备中 → 进行中 → 已完结 / 已取消}。
 * **已完结与已取消都是终态**——再结束 / 再取消一律 40902（改状态，不删行）；
 * 这两个终态也正是「历史战役 / 历史对局」的口径（{@link #TERMINAL}）。
 */
public final class CampaignStatuses {

    public static final String PREPARING = "PREPARING";
    public static final String ONGOING = "ONGOING";
    /**
     * 暂停中（用户 2026-12-13）：店家可以暂停战役，暂停后所有角色都不能再行动，恢复后回到 ONGOING。
     *
     * 为什么做成状态而不是布尔列：暂停与进行中是互斥的两个阶段（不可能同时成立），
     * 用状态表达就不会出现「进行中 = true 且 已暂停 = true」这种自相矛盾的行；
     * 而且列表 / 详情页的状态标签与筛选都走字典，加一个码值即可自动生效。
     * 为什么不是终态：暂停可以随时恢复，isTerminal 必须为 false，否则恢复不了。
     */
    public static final String PAUSED = "PAUSED";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";

    /**
     * 「还没结束」：玩家的「我参加的战役（在团 / 进行中）」、角色卡的「战役中锁定」按这三个状态筛。
     *
     * PAUSED 必须在这里：暂停只是暂时不能行动，战役并没有结束——玩家仍要能看到它，
     * 卡也仍然处于「战役中」不能拆。漏了它会出现「一暂停，玩家列表里这场战役就消失、
     * 角色卡还能被随意改」的双重错。
     */
    public static final List<String> OPEN = List.of(PREPARING, ONGOING, PAUSED);

    /**
     * 动作闸门（用户 2026-12-13）：**暂停中**一律拒绝，其余状态沿用既有口径。
     *
     * 为什么不写成「必须 ONGOING」：那样会顺手改掉一条既有裁定——
     * 业务规则 §18.1 #4「先手未结算（`turn_order` 全空）时谁都能动」，
     * 而筹备中的战役正是这一态（功能上允许动作，界面靠面板拦）。本批只加「暂停」这一档，
     * 不扩大改动面：实测把闸门写成必须 ONGOING 会打红 12 条既有用例（12 个动作在筹备中执行）。
     */
    public static boolean blocksActions(String status) {
        return PAUSED.equals(status);
    }

    /** 「历史」：已完结 ∪ 已取消。店家的历史战役、玩家的历史对局都用它。 */
    public static final List<String> TERMINAL = List.of(COMPLETED, CANCELLED);

    /** 是不是终态——终态战役不再接受排场次 / 拉人 / 结束 / 取消。 */
    public static boolean isTerminal(String status) {
        return TERMINAL.contains(status);
    }

    private CampaignStatuses() {
    }
}
