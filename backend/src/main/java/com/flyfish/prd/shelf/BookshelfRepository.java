package com.flyfish.prd.shelf;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BookshelfRepository extends JpaRepository<BookshelfEntity, String> {

    List<BookshelfEntity> findByShopIdOrderByCreatedAtAsc(String shopId);
}
