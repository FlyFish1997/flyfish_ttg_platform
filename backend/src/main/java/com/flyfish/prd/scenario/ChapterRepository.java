package com.flyfish.prd.scenario;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChapterRepository extends JpaRepository<ChapterEntity, String> {

    List<ChapterEntity> findByScenarioIdOrderByChapterNoAsc(String scenarioId);
}
