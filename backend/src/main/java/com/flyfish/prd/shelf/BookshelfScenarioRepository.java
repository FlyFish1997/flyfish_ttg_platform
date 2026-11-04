package com.flyfish.prd.shelf;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BookshelfScenarioRepository extends JpaRepository<BookshelfScenarioEntity, String> {

    List<BookshelfScenarioEntity> findByBookshelfIdOrderByCreatedAtAsc(String bookshelfId);

    Optional<BookshelfScenarioEntity> findByBookshelfIdAndScenarioId(String bookshelfId, String scenarioId);

    /**
     * 某个剧本在**所有书架**上的条目。契约 §34：撤回分享 / 转让后要按剧本把已上架条目批量下架
     * （契约 §34.2 第 3/4 行），所以需要这个方向的反查——原来的两个方法都只认书架。
     */
    List<BookshelfScenarioEntity> findByScenarioId(String scenarioId);
}
