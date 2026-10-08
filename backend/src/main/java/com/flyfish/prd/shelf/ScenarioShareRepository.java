package com.flyfish.prd.shelf;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ScenarioShareRepository extends JpaRepository<ScenarioShareEntity, String> {

    List<ScenarioShareEntity> findByScenarioIdOrderByCreatedAtAsc(String scenarioId);

    /** 别人分享给我的。 */
    List<ScenarioShareEntity> findByToUserIdOrderByCreatedAtDesc(String toUserId);

    Optional<ScenarioShareEntity> findByScenarioIdAndToUserId(String scenarioId, String toUserId);
}
