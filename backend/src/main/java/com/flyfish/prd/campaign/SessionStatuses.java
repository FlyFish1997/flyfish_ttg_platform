package com.flyfish.prd.campaign;

import java.util.List;

/**
 * 场次状态码值，对应字典 {@code SESSION_STATUS}。
 *
 * 状态图：{@code 计划中 → 已结束 / 已取消}。两个终态都回不去（再开始 / 再结束 / 再取消 → 40902）。
 *
 * `progress_chapter_id`（本场跑到哪一章）是**这一场自己的记录**：只在本场结束时写，
 * 「算进进度」的判据也只有已结束场次（{@link #COUNTED}）。
 *
 * ⚠️ 批次 64（契约 §64.2）起它**不再是战役进度的唯一真源**：用户要求「主持人可以在不结束场次的
 * 条件下推进章节」，推导不出一个可写进度，于是战役表的 `current_chapter_no` 成了当前值。
 * 两者的关系是：结束场次写 `progress_chapter_id` 时**同事务**把 `current_chapter_no`
 * 抬到该章（只升不降）；反过来 `current_chapter_no` 还能由「推进章节」端点单独抬升。
 */
public final class SessionStatuses {

    public static final String PLANNED = "PLANNED";
    public static final String FINISHED = "FINISHED";
    public static final String CANCELLED = "CANCELLED";

    /** 「算进进度」的状态：只有已结束的场次才代表真的跑过。 */
    public static final List<String> COUNTED = List.of(FINISHED);

    private SessionStatuses() {
    }
}
