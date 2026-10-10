package com.flyfish.prd.map;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 地图仓储。
 *
 * `findByChapterId` 是**跨模块冻结签名**（§7.4 建筑模块要用），签名不要改：
 * 一个章节一张图，所以返回 {@link Optional} 而不是 List。
 */
public interface MapRepository extends JpaRepository<MapEntity, String> {

    /** 章节的地图；`uq_t_map_chapter` 保证至多一张。 */
    Optional<MapEntity> findByChapterId(String chapterId);

    /** 「我的地图」列表用：一次把名下章节的地图都取回来，避免逐个查（N+1）。 */
    List<MapEntity> findByChapterIdInOrderByCreatedAtDesc(Collection<String> chapterIds);
}
