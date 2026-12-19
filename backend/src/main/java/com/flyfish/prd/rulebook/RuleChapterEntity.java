package com.flyfish.prd.rulebook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 规则书章节。对应 {@code T_RULE_CHAPTER}。
 *
 * 两级树：{@code parentId == null} 的行是卷级目录节点（只有编号与标题，没有正文）；
 * {@code parentId != null} 的行是挂在某卷下、可阅读的章（{@code chapterContent} 非空）。
 */
@Entity
@Table(name = "T_RULE_CHAPTER")
public class RuleChapterEntity {

    public static final int MAX_NO_LENGTH = 32;
    public static final int MAX_TITLE_LENGTH = 200;
    /** 与 {@code T_RULE_CHAPTER.chapter_content} 的列宽一致。 */
    public static final int MAX_CONTENT_LENGTH = 20000;

    @Id
    @Column(name = "RULE_CHAPTER_ID", length = 32, nullable = false)
    private String ruleChapterId;

    @Column(name = "RULE_BOOK_ID", length = 32, nullable = false)
    private String ruleBookId;

    @Column(name = "PARENT_ID", length = 32)
    private String parentId;

    @Column(name = "CHAPTER_NO", length = MAX_NO_LENGTH, nullable = false)
    private String chapterNo;

    @Column(name = "CHAPTER_TITLE", length = MAX_TITLE_LENGTH, nullable = false)
    private String chapterTitle;

    @Column(name = "CHAPTER_CONTENT", length = MAX_CONTENT_LENGTH)
    private String chapterContent;

    @Column(name = "SORT_NO", nullable = false)
    private Integer sortNo;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected RuleChapterEntity() {
    }

    public boolean isVolume() {
        return parentId == null;
    }

    public String getRuleChapterId() {
        return ruleChapterId;
    }

    public void setRuleChapterId(String ruleChapterId) {
        this.ruleChapterId = ruleChapterId;
    }

    public String getRuleBookId() {
        return ruleBookId;
    }

    public void setRuleBookId(String ruleBookId) {
        this.ruleBookId = ruleBookId;
    }

    public String getParentId() {
        return parentId;
    }

    public void setParentId(String parentId) {
        this.parentId = parentId;
    }

    public String getChapterNo() {
        return chapterNo;
    }

    public void setChapterNo(String chapterNo) {
        this.chapterNo = chapterNo;
    }

    public String getChapterTitle() {
        return chapterTitle;
    }

    public void setChapterTitle(String chapterTitle) {
        this.chapterTitle = chapterTitle;
    }

    public String getChapterContent() {
        return chapterContent;
    }

    public void setChapterContent(String chapterContent) {
        this.chapterContent = chapterContent;
    }

    public Integer getSortNo() {
        return sortNo;
    }

    public void setSortNo(Integer sortNo) {
        this.sortNo = sortNo;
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
