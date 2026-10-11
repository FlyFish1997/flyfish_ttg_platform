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
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";

    /** 「还没结束」：玩家的「我参加的战役（在团 / 进行中）」按这两个状态筛。 */
    public static final List<String> OPEN = List.of(PREPARING, ONGOING);

    /** 「历史」：已完结 ∪ 已取消。店家的历史战役、玩家的历史对局都用它。 */
    public static final List<String> TERMINAL = List.of(COMPLETED, CANCELLED);

    /** 是不是终态——终态战役不再接受排场次 / 拉人 / 结束 / 取消。 */
    public static boolean isTerminal(String status) {
        return TERMINAL.contains(status);
    }

    private CampaignStatuses() {
    }
}
