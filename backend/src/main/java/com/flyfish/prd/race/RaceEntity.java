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
 * 两条使用线，别混：
 * - **批次 17**：`GET /api/race-attrs` 要返回「全部种族」，所以 {@code RaceAttrService} 用它读；
 * - **批次 20**（契约 §27）：种族定义自身的维护接口用 {@link RaceService} 读写本表。
 *
 * 种族值 `T_RACE_ATTR` **不在本实体上**：一张种族行配一行数值（{@link RaceAttrEntity}），
 * 新建种族时**不写数值行**——「没配 = 五项按 0 读」是批次 17 的冻结口径（§27.5）。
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

    /** 新建一个种族定义：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static RaceEntity create(String raceId, LocalDateTime now) {
        RaceEntity race = new RaceEntity();
        race.raceId = raceId;
        race.createdAt = now;
        race.updatedAt = now;
        return race;
    }

    public String getRaceId() {
        return raceId;
    }

    public String getRaceName() {
        return raceName;
    }

    public void setRaceName(String raceName) {
        this.raceName = raceName;
    }

    public String getRaceDesc() {
        return raceDesc;
    }

    public void setRaceDesc(String raceDesc) {
        this.raceDesc = raceDesc;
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

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
