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

    /**
     * 批次 40（契约 §47.2 第 5 条）：**某剧本下状态给定的战役**——待审闸门用它做
     * 「地图 → 章节 → 剧本 → 任一 OPEN 战役」的战役发现（`PositionService` 调用）。
     *
     * ⚠️ 这是本仓库里**唯一不按 `shop_id` 收口**的列表查询，刻意如此：同一张地图可能被
     * **多个店家**的战役共用（剧本可以上架到别的店），而 §47.2 的闸门口径是「任一命中即拦」。
     * 它**只服务于写端点的内部判定**，不对外提供"列出别人的战役"的能力——没有任何控制器
     * 直接暴露它（§14.1 权限矩阵不受影响）。
     *
     * 按 `created_at` 升序：同一剧本有多个战役时，报错信息里命中的那条决策因此稳定可复现。
     */
    List<CampaignEntity> findByScenarioIdAndStatusInOrderByCreatedAtAsc(String scenarioId,
                                                                       Collection<String> statuses);
}
