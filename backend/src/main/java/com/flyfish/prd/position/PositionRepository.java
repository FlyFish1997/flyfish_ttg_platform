package com.flyfish.prd.position;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 角色位置仓储。
 *
 * 表上有唯一约束 `uq_t_character_position_char_map (character_id, map_id)`，
 * 所以「一个角色在一张图上至多一行」是**数据库保证**的，不是靠这里的写法：
 * 放置/移动因此必须走 upsert（先查再改），不能每次 insert 新行。
 */
public interface PositionRepository extends JpaRepository<PositionEntity, String> {

    /** 一个角色在一张图上的位置。唯一约束保证至多一行。 */
    Optional<PositionEntity> findByCharacterIdAndMapId(String characterId, String mapId);

    /**
     * 一个角色的全部位置行（跨地图）。
     *
     * 「离场」在没有指定地图时要作用在这些行上——角色卡是**跨战役复用的全局资产**
     * （Q-11），所以同一个角色可能在不同地图上各有一行。
     */
    List<PositionEntity> findByCharacterIdOrderByUpdatedAtDesc(String characterId);
}
