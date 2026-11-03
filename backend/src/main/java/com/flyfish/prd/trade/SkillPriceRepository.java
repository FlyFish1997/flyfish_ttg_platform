package com.flyfish.prd.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 技能价格查询（{@code T_SKILL_PRICE}，接口契约 §68.6）。
 *
 * 过滤写进方法名而不是让调用方查全表再筛（与 `ItemPriceRepository` / `SkillRepository` 同一条纪律）：
 * 「某店家的价」「一组店家对某技能某种货币的价」都是**对外行为**。
 *
 * **顺序是接口契约的一部分**：店家价格列表按 `updated_at` 倒序（§68.6 原文）、同一时刻按主键升序兜底，
 * 与 `GET /api/skills/{id}/prices` 的「最近改过的在前」一致，前端不用每次重排。
 */
public interface SkillPriceRepository extends JpaRepository<SkillPriceEntity, String> {

    /** 某技能的全部价格行（含停用），`updated_at` 倒序 + 主键升序兜底。 */
    List<SkillPriceEntity> findBySkillIdOrderByUpdatedAtDescSkillPriceIdAsc(String skillId);

    /** 唯一索引 `uq_t_skill_price_01` 的前置查询：一个店家对同一 (技能, 货币) 只有一行。 */
    Optional<SkillPriceEntity> findByShopIdAndSkillIdAndCurrencyItemId(
            String shopId, String skillId, String currencyItemId);

    /** 一批店家的技能价格行（商城聚合「本组最低价」用；状态由调用方按需过滤）。 */
    List<SkillPriceEntity> findByShopIdIn(Collection<String> shopIds);

    /**
     * 一批店家对**同一对** (技能, 货币) 的价格行（购买判序里的「本组最低价」）。
     *
     * 刻意不在这里过滤状态：价格行是否上架由调用方判（「未定价」与「已下架」都归到同一个
     * `40000`，见 {@code AbilityShopService}），这样仓储只有一层含义。
     */
    List<SkillPriceEntity> findByShopIdInAndSkillIdAndCurrencyItemId(
            Collection<String> shopIds, String skillId, String currencyItemId);
}
