package com.flyfish.prd.worldview;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorldviewRepository extends JpaRepository<WorldviewEntity, String> {

    /** 「我创建的」列表（含停用，§42.3）。 */
    List<WorldviewEntity> findByCreatorIdOrderByCreatedAtDesc(String creatorId);
}
