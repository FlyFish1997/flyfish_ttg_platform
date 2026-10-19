package com.flyfish.prd.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 物品价格查询（`T_ITEM_PRICE`，批次 25 / D41）。
 *
 * 过滤写在方法名里（与 `ItemRepository` / `WarehouseItemRepository` 同一条纪律）：
 * 「某店家自己的价」「一组店家对同一 (物品, 货币) 的价」都是**对外行为**，
 * 不留给调用方查全表再筛。
 *
 * **顺序是接口契约的一部分**：店家价格列表按 `(item_id, currency_item_id)` 升序——
 * 同一店家的价格行顺序稳定，前端不用每次重排（与其它列表同一条做法）。
 */
public interface ItemPriceRepository extends JpaRepository<ItemPriceEntity, String> {

    /** 唯一约束 `uq_t_item_price_01` 的前置查询：一个店家的同一对 (物品, 货币) 只有一行。 */
    Optional<ItemPriceEntity> findByShopIdAndItemIdAndCurrencyItemId(
            String shopId, String itemId, String currencyItemId);

    /** 某店家的全部价格行（店家价格表页），顺序稳定见类注释。 */
    List<ItemPriceEntity> findByShopIdOrderByItemIdAscCurrencyItemIdAsc(String shopId);

    /** 一批店家的全部价格行（玩家商店聚合「本组最低价」用）。 */
    List<ItemPriceEntity> findByShopIdIn(Collection<String> shopIds);

    /**
     * 一批店家对**同一对** (物品, 货币) 的价格行（最低价查找）。
     *
     * 刻意不在这里过滤物品 / 货币的启用状态：价格查找只看「本组有没有这个价」，
     * 物品是否启用由购买 / 出售自己的判序去判（§32.5 第 ② ③ 步）——两件事分开，
     * 才能在 ORDER 里给出正确的错误码（未定价 `40000` vs 物品停用 `40000` 的消息不同）。
     */
    List<ItemPriceEntity> findByShopIdInAndItemIdAndCurrencyItemId(
            Collection<String> shopIds, String itemId, String currencyItemId);
}
