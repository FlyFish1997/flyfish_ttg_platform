package com.flyfish.prd.race;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 种族定义。对应 {@code T_RACE}——真源是 {@code tools/schema/designs/t-race.json}，这里只映射，
 * 不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 本类只为本批的**种族数值接口**服务：`GET /api/race-attrs` 要返回「全部种族」，
 * 所以需要把 {@code T_RACE} 读出来（此前它只被 {@code ReferenceValidator} 用 SQL 查存在性）。
 * 种族自身的维护接口不在本批（契约 §25.9），所以这里没有任何写方法。
 */
@Entity
@Table(name = "T_RACE")
public class RaceEntity {

    @Id
    @Column(name = "RACE_ID", length = 32, nullable = false)
    private String raceId;

    @Column(name = "RACE_NAME", length = 200)
    private String raceName;

    @Column(name = "RACE_DESC", length = 2000)
    private String raceDesc;

    /** 状态，取字典 {@code ENABLE_STATUS}。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected RaceEntity() {
    }

    public String getRaceId() {
        return raceId;
    }

    public String getRaceName() {
        return raceName;
    }

    public String getRaceDesc() {
        return raceDesc;
    }

    public String getStatus() {
        return status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
