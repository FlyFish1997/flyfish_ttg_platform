package com.flyfish.prd.scenario;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChapterRepository extends JpaRepository<ChapterEntity, String> {

    List<ChapterEntity> findByScenarioIdOrderByChapterNoAsc(String scenarioId);

    /**
     * 独立章节：**还没被任何剧本使用**的那些（`scenario_id` 为空）。
     * Q-55：章节可以先于剧本创建，之后才被某个剧本使用。
     */
    List<ChapterEntity> findByScenarioIdIsNullAndCreatorIdOrderByUpdatedAtDesc(String creatorId);
}
