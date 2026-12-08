package com.flyfish.prd.campaignsnapshot;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 战役建筑镜像仓储（{@code T_CAMPAIGN_BUILDING_SNAPSHOT}，契约 §149.2 / 业务规则 §90 R1）。
 *
 * <p>写入只经 {@link CampaignSnapshotManager}（镜像的建与判的唯一写入口）；本仓储对包外只读，
 * 查询口径一律带 {@code campaign_id}——镜像行按战役隔离，不提供跨战役按来源建筑取行的查询。
 */
public interface CampaignBuildingSnapshotRepository
        extends JpaRepository<CampaignBuildingSnapshotEntity, String> {

    /** 本战役全部建筑镜像行（镜像读口用；排序由调用方做）。 */
    List<CampaignBuildingSnapshotEntity> findByCampaignId(String campaignId);

    /** 镜像幂等判据（唯一键 {@code uq_t_campaign_building_snapshot} 的服务层查法）。 */
    boolean existsByCampaignIdAndSourceMapBuildingId(String campaignId, String sourceMapBuildingId);
}
