package com.flyfish.prd.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 天赋价格查询（{@code T_TALENT_PRICE}，接口契约 §68.6）。
 *
 * 与 {@link SkillPriceRepository} **逐一对应**（只把 `skillId` 换成 `talentId`），
 * 排序口径同样钉在方法名上：`updated_at` 倒序 + 主键升序兜底。
 */
public interface TalentPriceRepository extends JpaRepository<TalentPriceEntity, String> {

    /** 某天赋的全部价格行（含停用），`updated_at` 倒序 + 主键升序兜底。 */
    List<TalentPriceEntity> findByTalentIdOrderByUpdatedAtDescTalentPriceIdAsc(String talentId);

    /** 唯一索引 `uq_t_talent_price_01` 的前置查询：一个店家对同一 (天赋, 货币) 只有一行。 */
    Optional<TalentPriceEntity> findByShopIdAndTalentIdAndCurrencyItemId(
            String shopId, String talentId, String currencyItemId);

    /** 一批店家的天赋价格行（商城聚合「本组最低价」用；状态由调用方按需过滤）。 */
    List<TalentPriceEntity> findByShopIdIn(Collection<String> shopIds);

    /** 一批店家对**同一对** (天赋, 货币) 的价格行（购买判序里的「本组最低价」）。 */
    List<TalentPriceEntity> findByShopIdInAndTalentIdAndCurrencyItemId(
            Collection<String> shopIds, String talentId, String currencyItemId);
}
