package com.flyfish.prd.worldview;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ScenarioWorldviewSnapshotRepository
        extends JpaRepository<ScenarioWorldviewSnapshotEntity, String> {

    Optional<ScenarioWorldviewSnapshotEntity> findByScenarioId(String scenarioId);

    /** 冻结判定的唯一入口：快照存在 = 已冻结（不看剧本状态，§42.4.2）。 */
    boolean existsByScenarioId(String scenarioId);
}
