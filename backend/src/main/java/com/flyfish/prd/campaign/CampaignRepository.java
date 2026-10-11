package com.flyfish.prd.campaign;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * 战役仓储。
 *
 * 所有列表查询都**按 `shop_id` 收口**：店家只看得到自己的战役（§14.1 权限矩阵），
 * 没有"列出全部战役"这种查询——那等于给越权留了个口子。
 */
public interface CampaignRepository extends JpaRepository<CampaignEntity, String> {

    List<CampaignEntity> findByShopIdOrderByCreatedAtDesc(String shopId);

    List<CampaignEntity> findByShopIdAndStatusOrderByCreatedAtDesc(String shopId, String status);

    /** 历史战役：已完结 ∪ 已取消（{@link CampaignStatuses#TERMINAL}）。 */
    List<CampaignEntity> findByShopIdAndStatusInOrderByCreatedAtDesc(String shopId, Collection<String> statuses);

    /** 玩家侧：一次把"我参加的战役"这些 id 取回来，避免逐个查（N+1）。 */
    List<CampaignEntity> findByCampaignIdIn(Collection<String> campaignIds);
}
