package com.flyfish.prd.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 场次（一次实际开团）。对应 {@code T_SESSION}。
 *
 * 三件事刻意写在这里：
 * 1. `session_no` = **本战役的第几场**，由服务端取"该战役已有最大 + 1"（唯一约束
 *    `(campaign_id, session_no)` 兜底）——不让调用方声明序号。
 * 2. `progress_chapter_id` 是**这一场跑到哪一章**的记录：只在本场结束时写，且必须属于
 *    该战役的剧本（应用层校验第 5 条）。⚠️ 批次 64（契约 §64.2）起它**不再是战役当前进度**——
 *    当前进度在 `T_CAMPAIGN.current_chapter_no`（可被「推进章节」端点单独抬升），
 *    结束场次写这一列时只是顺带把战役进度抬上去（只升不降）。
 * 3. 计划与实际**分开放**（`planned_*` / `actual_*`）：排期是一回事、真开团是另一回事，
 *    合成一组就再也说不清"这场是改了计划还是真的开了"。
 */
@Entity
@Table(name = "T_SESSION")
public class SessionEntity {

    @Id
    @Column(name = "SESSION_ID", length = 32, nullable = false)
    private String sessionId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "SESSION_NO", nullable = false)
    private Integer sessionNo;

    /** 本场结束时跑到哪一章；未推进留空。 */
    @Column(name = "PROGRESS_CHAPTER_ID", length = 32)
    private String progressChapterId;

    @Column(name = "PLANNED_START_AT")
    private LocalDateTime plannedStartAt;

    @Column(name = "PLANNED_END_AT")
    private LocalDateTime plannedEndAt;

    @Column(name = "ACTUAL_START_AT")
    private LocalDateTime actualStartAt;

    @Column(name = "ACTUAL_END_AT")
    private LocalDateTime actualEndAt;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "SUMMARY", length = 2000)
    private String summary;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SessionEntity() {
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public Integer getSessionNo() {
        return sessionNo;
    }

    public void setSessionNo(Integer sessionNo) {
        this.sessionNo = sessionNo;
    }

    public String getProgressChapterId() {
        return progressChapterId;
    }

    public void setProgressChapterId(String progressChapterId) {
        this.progressChapterId = progressChapterId;
    }

    public LocalDateTime getPlannedStartAt() {
        return plannedStartAt;
    }

    public void setPlannedStartAt(LocalDateTime plannedStartAt) {
        this.plannedStartAt = plannedStartAt;
    }

    public LocalDateTime getPlannedEndAt() {
        return plannedEndAt;
    }

    public void setPlannedEndAt(LocalDateTime plannedEndAt) {
        this.plannedEndAt = plannedEndAt;
    }

    public LocalDateTime getActualStartAt() {
        return actualStartAt;
    }

    public void setActualStartAt(LocalDateTime actualStartAt) {
        this.actualStartAt = actualStartAt;
    }

    public LocalDateTime getActualEndAt() {
        return actualEndAt;
    }

    public void setActualEndAt(LocalDateTime actualEndAt) {
        this.actualEndAt = actualEndAt;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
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
