package com.flyfish.prd.rulebook;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RuleChapterRepository extends JpaRepository<RuleChapterEntity, String> {

    /** 一本书的全部目录行（卷 + 章）；顺序由读侧按 {@code sortNo} 排。 */
    List<RuleChapterEntity> findByRuleBookId(String ruleBookId);
}
