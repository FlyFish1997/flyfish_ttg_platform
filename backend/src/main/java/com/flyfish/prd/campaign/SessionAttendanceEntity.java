package com.flyfish.prd.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 出勤（场次 × 玩家）。对应 {@code T_SESSION_ATTENDANCE}。
 *
 * 唯一约束 `(session_id, user_id)` 决定了「记出勤」是 **upsert**：
 * 同一个人同一场只留一行，改状态是改那一行而不是插新行。
 *
 * 记出勤的**前提是"这个人是战役成员"**（应用层校验第 6 条，见
 * {@link CampaignService#recordAttendance}）——出勤表本身不表达这件事，
 * 它只是一张"场次 × 用户"的事实表。
 */
@Entity
@Table(name = "T_SESSION_ATTENDANCE")
public class SessionAttendanceEntity {

    @Id
    @Column(name = "ATTENDANCE_ID", length = 32, nullable = false)
    private String attendanceId;

    @Column(name = "SESSION_ID", length = 32, nullable = false)
    private String sessionId;

    @Column(name = "USER_ID", length = 32, nullable = false)
    private String userId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SessionAttendanceEntity() {
    }

    public String getAttendanceId() {
        return attendanceId;
    }

    public void setAttendanceId(String attendanceId) {
        this.attendanceId = attendanceId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
