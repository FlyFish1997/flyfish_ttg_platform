package com.flyfish.prd.trade;

import com.flyfish.prd.item.ItemEntity;

import java.time.LocalDateTime;

/**
 * 技能 / 天赋价格表的传输对象（接口契约 §68.6）。
 *
 * 与项目其它模块一致的纪律：
 *
 * 1. **入参不挂 Bean Validation**：`price` 的 `1..999999` 与「哪一条先判」都是契约的**顺序**要求
 *    （定义不存在 → 写权 → 价格 → 货币），交给框架会把判序从契约手里拿走
 *    （与 `ItemPriceDtos` / `SkillDtos` 同一条理由）。
 * 2. **两张表各有一个视图**：{@link SkillPriceView} 与 {@link TalentPriceView} 的字段名分别是
 *    `skillId` / `talentId`（契约 §68.6 原文），其余 5 项同形。刻意不抽公共 record：
 *    抽出「共性」就得给字段名加一层映射，而前端拿到的正是字段名本身。
 *
 * 价格行**不物理删除**（§68.6 末行）：下架 = `status = DISABLED`，行保留，再次上架复用同一行。
 */
public final class AbilityPriceDtos {

    private AbilityPriceDtos() {
    }

    // ---------- 请求体 ----------

    /** 设价 / 改价 `{price}`：整数、`1 ≤ price ≤ 999999`（§68.6）。 */
    public record SavePriceRequest(Integer price) {
    }

    // ---------- 响应 ----------

    /**
     * 技能价格行视图（**6 项**，契约 §68.6）：`{skillId, currencyItemId, currencyName, price, status, updatedAt}`。
     *
     * `currencyName` 从 `T_ITEM` 摊平进来：定义页的行内定价区一次请求就能渲染货币名，
     * 不必再对每个货币调一次物品详情（与 `ItemPriceDtos.PriceRowView` 同一条做法）。
     * 货币物品物理缺失时给 `null`（脏数据防御，不让整页 500）。
     */
    public record SkillPriceView(
            String skillId,
            String currencyItemId,
            String currencyName,
            Integer price,
            String status,
            LocalDateTime updatedAt) {

        static SkillPriceView of(SkillPriceEntity row, ItemEntity currency) {
            return new SkillPriceView(
                    row.getSkillId(), row.getCurrencyItemId(),
                    currency == null ? null : currency.getItemName(),
                    row.getPrice(), row.getStatus(), row.getUpdatedAt());
        }
    }

    /** 天赋价格行视图（6 项）：除字段名 `talentId` 外与 {@link SkillPriceView} 同形。 */
    public record TalentPriceView(
            String talentId,
            String currencyItemId,
            String currencyName,
            Integer price,
            String status,
            LocalDateTime updatedAt) {

        static TalentPriceView of(TalentPriceEntity row, ItemEntity currency) {
            return new TalentPriceView(
                    row.getTalentId(), row.getCurrencyItemId(),
                    currency == null ? null : currency.getItemName(),
                    row.getPrice(), row.getStatus(), row.getUpdatedAt());
        }
    }

    /**
     * **商城聚合用的一行**：`{abilityId, currencyItemId, price}`。
     *
     * 它刻意不带「技能 / 天赋」字段：调用方按表分别取（{@code SkillPriceService} 与
     * {@code TalentPriceService} 各出一个列表），聚合时由调用方决定这行属于哪种能力类型。
     * 这是**内部读口径**，不是对外响应形状——对外是 `AbilityShopItemView`。
     */
    public record AbilityPriceLine(String abilityId, String currencyItemId, int price) {
    }
}
