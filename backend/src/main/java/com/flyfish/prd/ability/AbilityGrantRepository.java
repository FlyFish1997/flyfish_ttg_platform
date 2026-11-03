package com.flyfish.prd.ability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 待授予行查询（{@code T_ABILITY_GRANT}，接口契约 §68.7）。
 *
 * **归属写进方法名**（与 `WarehouseItemRepository` / `CharacterTalentRepository` 同一条纪律）：
 * 「我的清单」「我的某状态清单」「按 id + 归属取一行」都是对外行为，不留给调用方查全表再筛——
 * 查全表再筛最容易漏掉那一次归属判断，而漏掉的后果是把别人的凭据交出去。
 *
 * 顺序写在方法名里：`created_at` 倒序（最近买的在前）、`grant_id` 升序兜底（同一时刻顺序稳定，
 * §68.7 明文「`created_at` 倒序」）。
 */
public interface AbilityGrantRepository extends JpaRepository<AbilityGrantEntity, String> {

    /** 我的全部待授予行。 */
    List<AbilityGrantEntity> findByOwnerUserIdOrderByCreatedAtDescGrantIdAsc(String ownerUserId);

    /** 我的某一状态的行（`?status=PENDING|GRANTED`）。 */
    List<AbilityGrantEntity> findByOwnerUserIdAndStatusOrderByCreatedAtDescGrantIdAsc(
            String ownerUserId, String status);

    /** 按 id + 归属取一行：「不存在」与「是别人的」在这里就是同一个答案（`40430`）。 */
    Optional<AbilityGrantEntity> findByGrantIdAndOwnerUserId(String grantId, String ownerUserId);
}
