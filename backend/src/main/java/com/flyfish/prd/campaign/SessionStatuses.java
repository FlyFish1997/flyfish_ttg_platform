package com.flyfish.prd.campaign;

import java.util.List;

/**
 * 场次状态码值，对应字典 {@code SESSION_STATUS}。
 *
 * 状态图：{@code 计划中 → 已结束 / 已取消}。两个终态都回不去（再开始 / 再结束 / 再取消 → 40902）。
 *
 * `progress_chapter_id`（本场跑到哪一章）是**战役进度的唯一真源**：
 * 战役表上刻意**不加进度字段**——进度 = 最新一场已结束场次的 `progress_chapter_id`。
 * 这样"改进度"永远只是"改那一场"，不会出现两份互相矛盾的进度。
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
