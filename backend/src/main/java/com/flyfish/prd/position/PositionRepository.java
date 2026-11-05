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

    /**
     * 一张图上的全部位置行（批次 74 / D94：地图编辑页「谁在图上」的读源）。
     *
     * 调用方（{@code MapService#charactersOn}）自己过滤 `status = ON_MAP`——
     * 刻意**不**把状态写进方法名：`OFF_MAP` 行在地图编辑页也是"有记录"这个事实的一部分，
     * 将来要做「历史站位」之类仍然用得到同一份查询。
     */
    List<PositionEntity> findByMapId(String mapId);

    /**
     * 同一张图上、同一个坐标、且**在图上**（`status = ON_MAP`）的所有位置行。
     *
     * 用途只有一个：**同格占位唯一**（应用层校验第 35 条）。刻意**不加**数据库唯一约束
     * `(map_id, row_no, col_no)`——物品 / 技能 / 天赋要能声明「允许同格」这种例外，
     * 唯一约束会把合法例外一起拦掉（§16.6 的钉子）。离场（`OFF_MAP`）的行不算占位：
     * 人已经不在图上，格子不该被他占着。
     *
     * 返回**行列表**而不是 `count`：调用方要排除"正在移动的那个角色自己"（原地重放的 PUT
     * 不该把自己判成占位者）。
     */
    List<PositionEntity> findByMapIdAndRowNoAndColNoAndStatus(String mapId, Integer rowNo, Integer colNo,
                                                             String status);
}
