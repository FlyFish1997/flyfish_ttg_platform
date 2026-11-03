package com.flyfish.prd.trade;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 天赋价格。对应 {@code T_TALENT_PRICE}——**真源是 {@code tools/schema/designs/t-talent-price.json}**，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 与 {@link SkillPriceEntity} **完全同构**（只把 `skill_*` 换成 `talent_*`）。刻意各写一份而不抽基类：
 * 与 `SkillService` / `TalentService` 刻意并行是同一个理由——两张表的读侧聚合口径将来很可能分叉
 * （技能价格要带消耗信息、天赋价格不需要），现在抽出来的「共性」很快会变成要加开关的抽象。
 *
 * 三条要点与技能价格表逐字一致：带 `shop_id`（定价人 = 定义创建者）、唯一索引
 * `uq_t_talent_price_01 (shop_id, talent_id, currency_item_id)`、下架用状态表达不删行。
 */
@Entity
@Table(name = "T_TALENT_PRICE")
public class TalentPriceEntity {

    @Id
    @Column(name = "TALENT_PRICE_ID", length = 32, nullable = false)
    private String talentPriceId;

    /** 店家：存 `T_USER.user_id`，即**定价人**（定价权 = 定义的写权，§26 R6）。 */
    @Column(name = "SHOP_ID", length = 32)
    private String shopId;

    /** 被定价的天赋：存 `T_TALENT.talent_id`。 */
    @Column(name = "TALENT_ID", length = 32)
    private String talentId;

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

    protected TalentPriceEntity() {
        // JPA 需要
    }

    /** 新建一行价格（改价不新建行，见 {@link TalentPriceService} 的 upsert）。 */
    static TalentPriceEntity create(String talentPriceId, LocalDateTime now) {
        TalentPriceEntity row = new TalentPriceEntity();
        row.talentPriceId = talentPriceId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getTalentPriceId() {
        return talentPriceId;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getTalentId() {
        return talentId;
    }

    public void setTalentId(String talentId) {
        this.talentId = talentId;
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
