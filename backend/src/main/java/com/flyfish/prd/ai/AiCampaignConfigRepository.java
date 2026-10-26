package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 战役 AI 托管配置仓库（每战役最多一行）。 */
public interface AiCampaignConfigRepository extends JpaRepository<AiCampaignConfigEntity, String> {

    Optional<AiCampaignConfigEntity> findByCampaignId(String campaignId);

    List<AiCampaignConfigEntity> findByCampaignIdIn(java.util.Collection<String> campaignIds);

    /**
     * **自动轮转的扫描对象**（批次 45 / 契约 §51.2）：`ai_enabled = 1` 且 `auto_rotation_enabled = 1`。
     *
     * 用「等值查询 + 按 `campaignId` 升序」而不是 `@Query`：口径就是两个等值条件，写 SQL 只是
     * 把同一句话抄第二遍。两列都可空，`null` 不匹配 `1` —— 旧库重建后缺省「关」，符合契约。
     * 排序只为让同一次 tick 的处理顺序**可复现**（测试按它断言）。
     */
    List<AiCampaignConfigEntity> findByAiEnabledAndAutoRotationEnabledOrderByCampaignIdAsc(
            Integer aiEnabled, Integer autoRotationEnabled);
}
