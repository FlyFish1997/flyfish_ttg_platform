package com.flyfish.prd.campaign;

/**
 * 战役成员状态码值，对应字典 {@code CAMPAIGN_MEMBER_STATUS}。
 *
 * 只有两态：**在团 / 已退团**。「移出成员」是改状态而**不删行**（项目约定 2），
 * 所以成员表里可能留着一堆 {@link #LEFT} 行——**它们是"参与过"的证据**：
 *
 * - 「我参加的战役（在团）」只认 {@link #ACTIVE}；
 * - 而「我的历史对局」与「我在这场里的出勤」看的是**有没有成员行**（任何状态）——
 *   退团不该抹掉"我打过那几场"这件事（Q-18 未定，这里取不退历史的读法）。
 */
public final class MemberStatuses {

    public static final String ACTIVE = "ACTIVE";
    public static final String LEFT = "LEFT";

    private MemberStatuses() {
    }
}
