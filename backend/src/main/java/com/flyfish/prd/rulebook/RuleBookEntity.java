package com.flyfish.prd.rulebook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 规则书（系统内置的规则手册书籍）。对应 {@code T_RULE_BOOK}。
 *
 * 规则书只读：没有创建 / 编辑端点，正文来自 classpath 下的
 * {@code rulebook/rulebook.json}，启动时由 {@link RuleBookInitializer} 幂等入库。
 */
@Entity
@Table(name = "T_RULE_BOOK")
public class RuleBookEntity {

    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_DESC_LENGTH = 1000;
    public static final int MAX_EDITION_LENGTH = 64;

    @Id
    @Column(name = "RULE_BOOK_ID", length = 32, nullable = false)
    private String ruleBookId;

    @Column(name = "BOOK_NAME", length = MAX_NAME_LENGTH, nullable = false)
    private String bookName;

    @Column(name = "BOOK_DESC", length = MAX_DESC_LENGTH)
    private String bookDesc;

    @Column(name = "EDITION", length = MAX_EDITION_LENGTH)
    private String edition;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected RuleBookEntity() {
    }

    public String getRuleBookId() {
        return ruleBookId;
    }

    public void setRuleBookId(String ruleBookId) {
        this.ruleBookId = ruleBookId;
    }

    public String getBookName() {
        return bookName;
    }

    public void setBookName(String bookName) {
        this.bookName = bookName;
    }

    public String getBookDesc() {
        return bookDesc;
    }

    public void setBookDesc(String bookDesc) {
        this.bookDesc = bookDesc;
    }

    public String getEdition() {
        return edition;
    }

    public void setEdition(String edition) {
        this.edition = edition;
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
