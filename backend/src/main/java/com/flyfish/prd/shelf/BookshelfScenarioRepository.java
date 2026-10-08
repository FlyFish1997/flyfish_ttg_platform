package com.flyfish.prd.shelf;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BookshelfScenarioRepository extends JpaRepository<BookshelfScenarioEntity, String> {

    List<BookshelfScenarioEntity> findByBookshelfIdOrderByCreatedAtAsc(String bookshelfId);

    Optional<BookshelfScenarioEntity> findByBookshelfIdAndScenarioId(String bookshelfId, String scenarioId);
}
