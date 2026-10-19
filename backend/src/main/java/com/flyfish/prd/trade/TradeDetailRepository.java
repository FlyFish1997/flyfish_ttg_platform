package com.flyfish.prd.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * 交易明细查询（`T_TRADE_DETAIL`）。
 *
 * 明细**只按 trade_id 读**：本批没有「按物品查交易」的需求（交易记录只增不改、不分页）。
 * 排序固定为「创建时间升序 + 明细 ID」——同一事务里两行明细的 `created_at` 可能完全相同，
 * 靠主键兜底保证响应顺序稳定（购买/出售的 OUT / IN 两条始终同一顺序返回）。
 */
public interface TradeDetailRepository extends JpaRepository<TradeDetailEntity, String> {

    List<TradeDetailEntity> findByTradeIdOrderByCreatedAtAscTradeDetailIdAsc(String tradeId);

    /** 记录列表用：一次取一批交易的明细，避免逐交易查库（N+1）。 */
    List<TradeDetailEntity> findByTradeIdInOrderByCreatedAtAscTradeDetailIdAsc(Collection<String> tradeIds);
}
