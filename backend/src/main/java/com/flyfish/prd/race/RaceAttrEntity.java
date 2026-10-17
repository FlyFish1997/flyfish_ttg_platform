package com.flyfish.prd.race;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 种族数值（五项属性的种族初始值）。对应 {@code T_RACE_ATTR}——一种族一行。
 *
 * 真源是 {@code tools/schema/designs/t-race-attr.json}，表由生成器产出，**不手工改 schema.sql**。
 *
 * ⚠️ **五个数值列全部可空**，而且**行可以不存在**：契约 §25.1 / §4.5 第 1 条的口径是
 * 「行不存在或列为 NULL 一律按 0 读」。这里的映射刻意保留 `Integer`（而不是 `int`）——
 * 把 NULL 折成 0 是**读口径**（{@link RaceAttrs}），不是存储口径；存成 0 与没填过无法区分。
 */
@Entity
@Table(name = "T_RACE_ATTR")
public class RaceAttrEntity {

    /** 主键，存 {@code T_RACE.race_id}。**没有外键**（表设计约定 7），存在性由应用层保证。 */
    @Id
    @Column(name = "RACE_ID", length = 32, nullable = false)
    private String raceId;

    @Column(name = "STRENGTH")
    private Integer strength;

    @Column(name = "CONSTITUTION")
    private Integer constitution;

    @Column(name = "SPIRIT")
    private Integer spirit;

    @Column(name = "AGILITY")
    private Integer agility;

    @Column(name = "CHARM")
    private Integer charm;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected RaceAttrEntity() {
    }

    /** 新建一行：`raceId` 由服务层先校验存在，审计时间由服务层给。 */
    static RaceAttrEntity create(String raceId, LocalDateTime now) {
        RaceAttrEntity entity = new RaceAttrEntity();
        entity.raceId = raceId;
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }

    public String getRaceId() {
        return raceId;
    }

    public Integer getStrength() {
        return strength;
    }

    public void setStrength(Integer strength) {
        this.strength = strength;
    }

    public Integer getConstitution() {
        return constitution;
    }

    public void setConstitution(Integer constitution) {
        this.constitution = constitution;
    }

    public Integer getSpirit() {
        return spirit;
    }

    public void setSpirit(Integer spirit) {
        this.spirit = spirit;
    }

    public Integer getAgility() {
        return agility;
    }

    public void setAgility(Integer agility) {
        this.agility = agility;
    }

    public Integer getCharm() {
        return charm;
    }

    public void setCharm(Integer charm) {
        this.charm = charm;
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
