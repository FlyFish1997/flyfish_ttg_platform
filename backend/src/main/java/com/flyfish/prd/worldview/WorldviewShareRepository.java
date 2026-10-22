package com.flyfish.prd.worldview;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WorldviewShareRepository extends JpaRepository<WorldviewShareEntity, String> {

    /** 某个世界观的授权记录（含已撤回），只有创建者能看（§42.3）。 */
    List<WorldviewShareEntity> findByWorldviewIdOrderByCreatedAtAsc(String worldviewId);

    /** 授权给我的（含已撤回，调用方再按「有效授权」口径过滤）。 */
    List<WorldviewShareEntity> findByToUserIdOrderByCreatedAtDesc(String toUserId);

    /** 唯一约束 `(worldview_id, to_user_id)` 对应的单行——重复授权时复用这一行。 */
    Optional<WorldviewShareEntity> findByWorldviewIdAndToUserId(String worldviewId, String toUserId);
}
