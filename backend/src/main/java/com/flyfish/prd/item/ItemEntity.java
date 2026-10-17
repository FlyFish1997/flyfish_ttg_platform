package com.flyfish.prd.item;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 物品定义（全局库）。对应 {@code T_ITEM}——武器 / 防具 / 背包 / 消耗品 / 材料都是物品。
 *
 * 真源是 {@code tools/schema/designs/t-item.json}，表由生成器产出，**不手工改 schema.sql**。
 *
 * 三条要读的口径：
 * - **没有归属列**：物品定义是**全局库**，管理员维护，店家 / 玩家只读启用项（§5.4 第 3 条）。
 *   「某店家自己的物品」通过「发给哪个角色」体现，不通过物品定义归属体现。
 * - **`armor_part` / `capacity` 是条件字段**：前者只在 {@code item_type = ARMOR} 时填，
 *   后者只在 {@code item_type = BACKPACK} 时填，其余类型必须为空（§26.2）。数据库不拦，
 *   属于应用层校验——因为「为空」本身也是唯一合法状态，用 CHECK 表达反而更难读。
 * - **没有价格列**：购买 / 出售 / 货币本批不做（§26.7）。
 *
 * `effects`（物品固有数值修正）**不在这张表上**：它按 Q-24 / §5.4 第 9 条写进通用属性子表
 * {@code T_ATTR_VALUE}（{@code owner_type = ITEM}、{@code attr_code} 取字典 {@code CHAR_ATTR}），
 * 见 {@link ItemService}。
 *
 * `reserve_1/2/3` 刻意不映射——本期没有对外的读写口径，映射了也只是多一处要维护的空字段
 * （与 {@code DictItemEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_ITEM")
public class ItemEntity {

    @Id
    @Column(name = "ITEM_ID", length = 32, nullable = false)
    private String itemId;

    @Column(name = "ITEM_NAME", length = 200)
    private String itemName;

    /** 取字典 {@code ITEM_TYPE}（{@link ItemTypes}）。写入口必须校验。 */
    @Column(name = "ITEM_TYPE", length = 64)
    private String itemType;

    /** 取字典 {@code ARMOR_PART}（{@link ArmorParts}）；**仅防具填**，其余类型留空。 */
    @Column(name = "ARMOR_PART", length = 64)
    private String armorPart;

    /** 本物品**每件**占用的体积（≥ 0）。总量按 `volume × quantity` 算（校验第 17 条）。 */
    @Column(name = "VOLUME")
    private Integer volume;

    /** 可容纳的体积上限；**仅背包填**，其余类型留空。 */
    @Column(name = "CAPACITY")
    private Integer capacity;

    @Column(name = "ITEM_DESC", length = 2000)
    private String itemDesc;

    /** 效果说明（规则相关，先用文本描述；数值部分在 {@code T_ATTR_VALUE}）。 */
    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /** 0 不可堆叠 / 1 可堆叠。可堆叠物品同一角色只保留一行、数量累加，且不得上槽（Q-29）。 */
    @Column(name = "STACKABLE")
    private Integer stackable;

    /** 取字典 {@code ENABLE_STATUS}（{@link ItemStatuses}）。新定义的默认值是启用。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ItemEntity() {
    }

    /** 新建一个物品定义：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static ItemEntity create(String itemId, LocalDateTime now) {
        ItemEntity item = new ItemEntity();
        item.itemId = itemId;
        item.createdAt = now;
        item.updatedAt = now;
        return item;
    }

    public String getItemId() {
        return itemId;
    }

    public String getItemName() {
        return itemName;
    }

    public void setItemName(String itemName) {
        this.itemName = itemName;
    }

    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public String getArmorPart() {
        return armorPart;
    }

    public void setArmorPart(String armorPart) {
        this.armorPart = armorPart;
    }

    public Integer getVolume() {
        return volume;
    }

    public void setVolume(Integer volume) {
        this.volume = volume;
    }

    public Integer getCapacity() {
        return capacity;
    }

    public void setCapacity(Integer capacity) {
        this.capacity = capacity;
    }

    public String getItemDesc() {
        return itemDesc;
    }

    public void setItemDesc(String itemDesc) {
        this.itemDesc = itemDesc;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public Integer getStackable() {
        return stackable;
    }

    public void setStackable(Integer stackable) {
        this.stackable = stackable;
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
