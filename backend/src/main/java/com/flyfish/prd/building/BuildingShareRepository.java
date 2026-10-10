package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 建筑授权。
 *
 * 唯一约束是 {@code (building_id, to_user_id)}，所以「某人能否复制这个建筑」是一次点查
 * （{@link #findByBuildingIdAndToUserId}）；两个列表方法分别服务
 * 「这个建筑的授权列表（给所有者看）」与「别人授权给我复制的建筑」。
 */
public interface BuildingShareRepository extends JpaRepository<BuildingShareEntity, String> {

    Optional<BuildingShareEntity> findByBuildingIdAndToUserId(String buildingId, String toUserId);

    List<BuildingShareEntity> findByBuildingIdOrderByCreatedAtAsc(String buildingId);

    List<BuildingShareEntity> findByToUserIdOrderByCreatedAtDesc(String toUserId);
}
