package com.flyfish.prd.rulebook;

import org.springframework.data.jpa.repository.JpaRepository;

/** 规则书表只有一行（系统内置的《业务规则书》），读多写少。 */
public interface RuleBookRepository extends JpaRepository<RuleBookEntity, String> {
}
