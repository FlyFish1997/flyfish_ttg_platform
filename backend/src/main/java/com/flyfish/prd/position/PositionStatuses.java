package com.flyfish.prd.position;

/**
 * 位置状态码值，对应字典 {@code POSITION_STATUS}。
 *
 * 与 {@code ContentStatuses} / {@code CharacterStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 */
public final class PositionStatuses {

    /** 在图上。 */
    public static final String ON_MAP = "ON_MAP";

    /**
     * 已离场。用来表达「这个角色曾经在这张图上，现在不在」——**不物理删除行**（约定 2），
     * 这样"他来过这张图"这条历史还在。
     */
    public static final String OFF_MAP = "OFF_MAP";

    private PositionStatuses() {
    }
}
