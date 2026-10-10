package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 建筑形状格子（局部坐标）。
 *
 * 按行列升序取是刻意的：形状要么给用户看，要么用来算「形状占多大」，
 * 两种用途都需要**确定性的顺序**（同一份形状每次返回同一个次序，测试才断言得住）。
 */
public interface BuildingCellRepository extends JpaRepository<BuildingCellEntity, String> {

    List<BuildingCellEntity> findByBuildingIdOrderByRowNoAscColNoAsc(String buildingId);
}
