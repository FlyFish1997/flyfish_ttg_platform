package com.flyfish.prd.shelf;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 书架上的剧本。对应 {@code T_BOOKSHELF_SCENARIO}——书架与剧本的多对多关系。
 *
 * **唯一约束 `(bookshelf_id, scenario_id)` 带来一个后果**：下架之后再上架，
 * **不能插新行**，只能把已有那行改回「上架」。所以上架是 upsert、不是 insert——
 * 与角色背包里「同一种物品只保留一行」（应用层校验第 11 条）是同一类处理。
 */
@Entity
@Table(name = "T_BOOKSHELF_SCENARIO")
public class BookshelfScenarioEntity {

    @Id
    @Column(name = "BOOKSHELF_SCENARIO_ID", length = 32, nullable = false)
    private String bookshelfScenarioId;

    @Column(name = "BOOKSHELF_ID", length = 32, nullable = false)
    private String bookshelfId;

    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BookshelfScenarioEntity() {
    }

    public String getBookshelfScenarioId() {
        return bookshelfScenarioId;
    }

    public void setBookshelfScenarioId(String bookshelfScenarioId) {
        this.bookshelfScenarioId = bookshelfScenarioId;
    }

    public String getBookshelfId() {
        return bookshelfId;
    }

    public void setBookshelfId(String bookshelfId) {
        this.bookshelfId = bookshelfId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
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
