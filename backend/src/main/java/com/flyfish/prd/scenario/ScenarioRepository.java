package com.flyfish.prd.scenario;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ScenarioRepository extends JpaRepository<ScenarioEntity, String> {

    List<ScenarioEntity> findByCreatorIdOrderByCreatedAtDesc(String creatorId);
}
