package com.flyfish.prd.campaignsnapshot;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 战役 NPC 卡镜像仓储（{@code T_CAMPAIGN_CHARACTER_SNAPSHOT}）。
 *
 * 查询口径都带 {@code campaign_id} 或走战役角色回链：业务规则 §29 R3 明写
 * 「数值双轨只有 {@code CampaignSnapshotManager#assertWritePath} / {@code CampaignSnapshotReader}
 * 一处实现」，所以这里**不提供**「按 {@code source_character_id} 跨战役取行」之类会绕开
 * 战役隔离的查询。
 *
 * 写入只经 {@link CampaignSnapshotManager}（唯一写入口）；本仓储对包外只读。
 */
public interface CampaignCharacterSnapshotRepository
        extends JpaRepository<CampaignCharacterSnapshotEntity, String> {

    /** 「一个战役角色最多一份镜像」的幂等判据（唯一索引 idx_02 的服务层查法）。 */
    Optional<CampaignCharacterSnapshotEntity> findByCampaignCharacterId(String campaignCharacterId);

    /** 镜像幂等判据（唯一键 {@code uq_t_campaign_character_snapshot} 的服务层查法）。 */
    boolean existsByCampaignIdAndSourceCharacterId(String campaignId, String sourceCharacterId);

    /** （D95 站位双轨）这张实际卡在任一战役里有没有「启用」镜像行。 */
    boolean existsBySourceCharacterIdAndStatus(String sourceCharacterId, String status);

    /** 本战役全部镜像行（列表类读口用；排序由调用方做）。 */
    List<CampaignCharacterSnapshotEntity> findByCampaignId(String campaignId);
}
