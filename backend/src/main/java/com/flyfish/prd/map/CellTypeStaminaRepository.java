package com.flyfish.prd.map;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** {@code T_CELL_TYPE_STAMINA} 的仓储（唯一索引 {@code uq_t_cell_type_stamina} 建在 `cell_type` 上）。 */
public interface CellTypeStaminaRepository extends JpaRepository<CellTypeStaminaEntity, String> {

    Optional<CellTypeStaminaEntity> findByCellType(String cellType);
}
