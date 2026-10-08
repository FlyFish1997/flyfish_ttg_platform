package com.flyfish.prd.scenario;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 章节。对应 {@code T_CHAPTER}——属于某个剧本，有序号与正文。
 *
 * 两处依赖数据库而不是应用代码：
 * 1. **序号在同一剧本内唯一**（唯一约束 `(scenario_id, chapter_no)`）；
 * 2. **正文长度上限 20000**（列长度），超长会被库拦下而**不会静默截断**。
 *    应用层也校验一次，只是为了给出人话的错误码，不是为了替代库。
 */
@Entity
@Table(name = "T_CHAPTER")
public class ChapterEntity {

    /** 正文上限，与设计源里的列长度一致。 */
    public static final int MAX_CONTENT_LENGTH = 20000;

    @Id
    @Column(name = "CHAPTER_ID", length = 32, nullable = false)
    private String chapterId;

    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    @Column(name = "CHAPTER_NO", nullable = false)
    private Integer chapterNo;

    @Column(name = "CHAPTER_NAME", length = 200, nullable = false)
    private String chapterName;

    @Lob
    @Column(name = "CHAPTER_CONTENT", length = MAX_CONTENT_LENGTH)
    private String chapterContent;

    @Column(name = "CREATOR_ID", length = 32, nullable = false)
    private String creatorId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ChapterEntity() {
    }

    public String getChapterId() {
        return chapterId;
    }

    public void setChapterId(String chapterId) {
        this.chapterId = chapterId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
    }

    public Integer getChapterNo() {
        return chapterNo;
    }

    public void setChapterNo(Integer chapterNo) {
        this.chapterNo = chapterNo;
    }

    public String getChapterName() {
        return chapterName;
    }

    public void setChapterName(String chapterName) {
        this.chapterName = chapterName;
    }

    public String getChapterContent() {
        return chapterContent;
    }

    public void setChapterContent(String chapterContent) {
        this.chapterContent = chapterContent;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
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
