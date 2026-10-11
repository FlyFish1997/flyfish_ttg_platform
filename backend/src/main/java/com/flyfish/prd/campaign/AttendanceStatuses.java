package com.flyfish.prd.campaign;

import java.util.List;

/**
 * 出勤状态码值，对应字典 {@code ATTENDANCE_STATUS}。
 *
 * 四个码值就是"这一场这个人来没来"的全部可能：到场 / 迟到 / 缺席 / 请假。
 * 「到场 + 迟到」= 实际来了，「缺席 + 请假」= 没来；概况统计按这个分法给四个数
 * （见 {@code CampaignDtos.AttendanceSummary}），**不替前端做"算不算出席"的解释**。
 */
public final class AttendanceStatuses {

    public static final String PRESENT = "PRESENT";
    public static final String LATE = "LATE";
    public static final String ABSENT = "ABSENT";
    public static final String LEAVE = "LEAVE";

    /** 合法的四个码值——`PUT /attendance` 只收这四个，别的给 40000。 */
    public static final List<String> ALL = List.of(PRESENT, LATE, ABSENT, LEAVE);

    public static boolean isValid(String status) {
        return ALL.contains(status);
    }

    private AttendanceStatuses() {
    }
}
