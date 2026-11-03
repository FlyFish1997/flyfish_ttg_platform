package com.flyfish.prd.ability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 待授予行。对应 {@code T_ABILITY_GRANT}——**真源是
 * {@code tools/schema/designs/t-ability-grant.json}**，这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 一行 = 「某玩家买到（或将来由别处发到）的一件能力凭据，尚未落到任何角色卡上」（接口契约 §68.2 /
 * 业务规则 §26 R6）。
 *
 * 三条要点：
 *
 * 1. **`owner_user_id` 是唯一归属轴**：只有本人能看到与使用；「不存在」与「是别人的」给同一个答案
 *    （`40430`），不提供「这个 grantId 存不存在」的探测通道——与 `40416` / `40430` 同一条做法。
 * 2. **`ability_type` + `ability_id` 是多态引用**（字典 {@code ABILITY_TYPE}：`SKILL` / `TALENT`，
 *    沿 {@link AbilityTypes}）。不建两张表，理由是「待授予」这件事与能力类型无关。
 * 3. **行不物理删除**：授予成功后置 `GRANTED` 并记 `granted_character_id` / `granted_at`，
 *    重复授予同一条由状态挡住（`40954`）。
 *
 * `reserve_1/2/3` 刻意不映射（本期没有读写口径，与 `SkillPriceEntity` 同一条纪律）。
 */
@Entity
@Table(name = "T_ABILITY_GRANT")
public class AbilityGrantEntity {

    @Id
    @Column(name = "GRANT_ID", length = 32, nullable = false)
    private String grantId;

    /** 所属玩家：存 `T_USER.user_id`；只有本人能看到与使用。 */
    @Column(name = "OWNER_USER_ID", length = 32)
    private String ownerUserId;

    /** 能力类型，取字典 {@code ABILITY_TYPE}（{@link AbilityTypes#SKILL} / {@link AbilityTypes#TALENT}）。 */
    @Column(name = "ABILITY_TYPE", length = 64)
    private String abilityType;

    /** 能力定义 id：按 `ability_type` 指向 `T_SKILL.skill_id` 或 `T_TALENT.talent_id`。 */
    @Column(name = "ABILITY_ID", length = 32)
    private String abilityId;

    /** 来源交易（`T_TRADE`）；为空 = 不是购买来的（将来别的发放路径）。 */
    @Column(name = "TRADE_ID", length = 32)
    private String tradeId;

    /** 状态，取字典 {@code ABILITY_GRANT_STATUS}（{@link AbilityGrantStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    /** 授予到的角色卡（`T_CHARACTER.character_id`）；为空 = 尚未授予。 */
    @Column(name = "GRANTED_CHARACTER_ID", length = 32)
    private String grantedCharacterId;

    /** 授予时间；为空 = 尚未授予。 */
    @Column(name = "GRANTED_AT")
    private LocalDateTime grantedAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AbilityGrantEntity() {
        // JPA 需要
    }

    /** 新建一条待授予行（`PENDING`），主键与时间戳由服务层给。 */
    static AbilityGrantEntity create(String grantId, String ownerUserId, String abilityType,
                                     String abilityId, String tradeId, LocalDateTime now) {
        AbilityGrantEntity row = new AbilityGrantEntity();
        row.grantId = grantId;
        row.ownerUserId = ownerUserId;
        row.abilityType = abilityType;
        row.abilityId = abilityId;
        row.tradeId = tradeId;
        row.status = AbilityGrantStatuses.PENDING;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getGrantId() {
        return grantId;
    }

    public String getOwnerUserId() {
        return ownerUserId;
    }

    public String getAbilityType() {
        return abilityType;
    }

    public String getAbilityId() {
        return abilityId;
    }

    public String getTradeId() {
        return tradeId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getGrantedCharacterId() {
        return grantedCharacterId;
    }

    public void setGrantedCharacterId(String grantedCharacterId) {
        this.grantedCharacterId = grantedCharacterId;
    }

    public LocalDateTime getGrantedAt() {
        return grantedAt;
    }

    public void setGrantedAt(LocalDateTime grantedAt) {
        this.grantedAt = grantedAt;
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
