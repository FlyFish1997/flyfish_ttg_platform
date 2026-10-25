package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 战役 AI 托管配置仓库（每战役最多一行）。 */
public interface AiCampaignConfigRepository extends JpaRepository<AiCampaignConfigEntity, String> {

    Optional<AiCampaignConfigEntity> findByCampaignId(String campaignId);

    List<AiCampaignConfigEntity> findByCampaignIdIn(java.util.Collection<String> campaignIds);
}
