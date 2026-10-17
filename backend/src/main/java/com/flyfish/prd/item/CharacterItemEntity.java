package com.flyfish.prd.item;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色持有的物品。对应 {@code T_CHARACTER_ITEM}——一行 = 「某个角色身上的某件东西」。
 *
 * 真源是 {@code tools/schema/designs/t-character-item.json}，表由生成器产出。
 *
 * 两个维度分开，别混：
 * - **在哪个位置**由 {@link #equipSlot} 表达：六个装备槽码值之一，或**为空 = 散放在背包里**；
 * - **还拥有 / 已移除**由 {@link #status} 表达（{@link HoldStatuses}）。
 *
 * 由此推出两条必须由应用层守住的约束：
 *
 * 1. **唯一索引 `uq_t_character_item_slot (character_id, equip_slot)` 不带 status**——
 *    已移除的行若还留着槽位，会把那个槽永久占死。所以**移除必须同时清空 `equip_slot`**
 *    （应用层校验第 12 条，§5.4 第 7 条）；
 * 2. **可堆叠物品同一角色同一物品只保留一行**（应用层校验第 11 条）：数量用 {@link #quantity}
 *    累加，不新建行。这一条没有数据库唯一约束兜底（约束条件里会带上 item_id + status，
 *    而「不可堆叠物品可以有多行」是合法的），只能靠 {@link CharacterItemService}。
 *
 * 本类**不映射** `reserve_1/2/3`（本批没有读写口径）。
 */
@Entity
@Table(name = "T_CHARACTER_ITEM")
public class CharacterItemEntity {

    @Id
    @Column(name = "CHARACTER_ITEM_ID", length = 32, nullable = false)
    private String characterItemId;

    /** 存 `T_CHARACTER.character_id`。**没有外键**（约定 7），存在性由服务层校验。 */
    @Column(name = "CHARACTER_ID", length = 32)
    private String characterId;

    /** 存 `T_ITEM.item_id`。引用的物品定义必须真实存在（校验第 8 条）。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /**
     * 装备位置（{@link EquipSlots}）；**空 = 散放在背包里**。
     *
     * 散放物品要求角色已装备背包、且散放体积之和不超过背包容量（校验第 10 / 17 条）；
     * NULL 不参与唯一索引比较，所以多行散放物品可以同时存在。
     */
    @Column(name = "EQUIP_SLOT", length = 64)
    private String equipSlot;

    /** 数量（可堆叠物品用）；不可堆叠物品恒 1。 */
    @Column(name = "QUANTITY")
    private Integer quantity;

    /** 取字典 {@code HOLD_STATUS}（{@link HoldStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterItemEntity() {
    }

    /** 新建一行持有记录（**一律散放**：`equip_slot` 留空，装备是另一个动作）。 */
    static CharacterItemEntity create(String characterItemId, LocalDateTime now) {
        CharacterItemEntity row = new CharacterItemEntity();
        row.characterItemId = characterItemId;
        row.createdAt = now;
        row.updatedAt = now;
        row.status = HoldStatuses.HELD;
        return row;
    }

    public String getCharacterItemId() {
        return characterItemId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public String getEquipSlot() {
        return equipSlot;
    }

    public void setEquipSlot(String equipSlot) {
        this.equipSlot = equipSlot;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public void setQuantity(Integer quantity) {
        this.quantity = quantity;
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
