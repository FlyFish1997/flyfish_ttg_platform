package com.flyfish.prd.scenario;

/**
 * 内容状态码值，对应字典 {@code SCENARIO_STATUS} 与 {@code CHAPTER_STATUS}。
 *
 * 与 {@code Roles} / {@code UserStatuses} 同理：真源在 {@code tools/schema/seeds/dict.json}，
 * 这里只是代码里的名字。
 *
 * 注意剧本比章节多一个 {@link #SCENARIO_ARCHIVED}——章节没有「归档」态，它的生命周期止于发布。
 */
public final class ContentStatuses {

    // ---- 剧本（SCENARIO_STATUS）----
    public static final String SCENARIO_DRAFT = "DRAFT";
    public static final String SCENARIO_PUBLISHED = "PUBLISHED";
    public static final String SCENARIO_ARCHIVED = "ARCHIVED";

    // ---- 章节（CHAPTER_STATUS）----
    public static final String CHAPTER_DRAFT = "DRAFT";
    public static final String CHAPTER_PUBLISHED = "PUBLISHED";

    private ContentStatuses() {
    }
}
