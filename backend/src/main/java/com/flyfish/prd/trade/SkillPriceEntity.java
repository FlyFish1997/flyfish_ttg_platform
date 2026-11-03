package com.flyfish.prd.trade;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 技能价格。对应 {@code T_SKILL_PRICE}——**真源是 {@code tools/schema/designs/t-skill-price.json}**，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 一行 = 「某店家把某个技能按某货币物品的单价」（接口契约 §68.2 / 业务规则 §26 R6）。
 *
 * 三条要点：
 *
 * 1. **带 `shop_id`**：同一 `(技能, 货币)` 可以被多个店家各定一个价；买家按**本组最低价**成交
 *    （`AbilityShopService`）。`shop_id` 是**定价人自己的 user_id**——定价权 = 定义写权
 *    （§26 R6），所以店家只能给自己的定义定价，这一列的取值就是调用者。
 * 2. **唯一索引 `uq_t_skill_price_01 (shop_id, skill_id, currency_item_id)`**：同一店家同一对
 *    (技能, 货币) 只有一行，改价是 upsert 而非新插一行（与 `T_ITEM_PRICE` 同一条口径）。
 * 3. **不物理删除**：下架 = `status = DISABLED`；再上架复用同一行（唯一键保证）。
 *
 * `reserve_1/2/3` 刻意不映射（本期没有读写口径，与 `ItemEntity` / `SkillEntity` 同一条纪律）。
 */
@Entity
@Table(name = "T_SKILL_PRICE")
public class SkillPriceEntity {

    @Id
    @Column(name = "SKILL_PRICE_ID", length = 32, nullable = false)
    private String skillPriceId;

    /** 店家：存 `T_USER.user_id`，即**定价人**（定价权 = 定义的写权，§26 R6）。 */
    @Column(name = "SHOP_ID", length = 32)
    private String shopId;

    /** 被定价的技能：存 `T_SKILL.skill_id`。 */
    @Column(name = "SKILL_ID", length = 32)
    private String skillId;

    /** 计价用的货币物品：存 `T_ITEM.item_id`，且该物品 `is_currency = 1`（应用层校验）。 */
    @Column(name = "CURRENCY_ITEM_ID", length = 32)
    private String currencyItemId;

    /** 单价：正整数（1..999999，§68.6）。 */
    @Column(name = "PRICE")
    private Integer price;

    /** 状态，取字典 {@code ENABLE_STATUS}：`ENABLED` 上架 / `DISABLED` 下架（行保留）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SkillPriceEntity() {
        // JPA 需要
    }

    /** 新建一行价格（改价不新建行，见 {@link SkillPriceService} 的 upsert）。 */
    static SkillPriceEntity create(String skillPriceId, LocalDateTime now) {
        SkillPriceEntity row = new SkillPriceEntity();
        row.skillPriceId = skillPriceId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getSkillPriceId() {
        return skillPriceId;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getSkillId() {
        return skillId;
    }

    public void setSkillId(String skillId) {
        this.skillId = skillId;
    }

    public String getCurrencyItemId() {
        return currencyItemId;
    }

    public void setCurrencyItemId(String currencyItemId) {
        this.currencyItemId = currencyItemId;
    }

    public Integer getPrice() {
        return price;
    }

    public void setPrice(Integer price) {
        this.price = price;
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
