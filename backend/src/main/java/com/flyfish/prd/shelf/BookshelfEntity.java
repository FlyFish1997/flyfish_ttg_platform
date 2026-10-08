package com.flyfish.prd.shelf;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** 书架。对应 {@code T_BOOKSHELF}——一个店家可以有多个书架。 */
@Entity
@Table(name = "T_BOOKSHELF")
public class BookshelfEntity {

    @Id
    @Column(name = "BOOKSHELF_ID", length = 32, nullable = false)
    private String bookshelfId;

    /** 所属店家。**由服务端按当前登录用户填**，绝不从请求体收。 */
    @Column(name = "SHOP_ID", length = 32, nullable = false)
    private String shopId;

    @Column(name = "BOOKSHELF_NAME", length = 200, nullable = false)
    private String bookshelfName;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BookshelfEntity() {
    }

    public String getBookshelfId() {
        return bookshelfId;
    }

    public void setBookshelfId(String bookshelfId) {
        this.bookshelfId = bookshelfId;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getBookshelfName() {
        return bookshelfName;
    }

    public void setBookshelfName(String bookshelfName) {
        this.bookshelfName = bookshelfName;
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
