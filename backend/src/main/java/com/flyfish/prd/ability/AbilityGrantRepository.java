package com.flyfish.prd.ability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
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

    /**
     * 一批玩家「是否已有这件能力」的凭据（**任意状态**，接口契约 §100.3 第 ⑦ 步 / 业务规则 §52 R4）。
     *
     * 店家的批量发放要先把「已有凭据」的目标放进 `skipped`（`reason = ALREADY_OWNED`），
     * 一次查完而不是逐玩家一次查询（拒绝 N+1）。**刻意不带状态条件**：§100.1 q4 拍板
     * 「`PENDING` / `GRANTED` 任意状态都算已拥有」，加状态过滤会把 `GRANTED` 的玩家重复发一份。
     *
     * 归属写进方法名，理由同类注释：发放是「往这个人名下写」，漏掉归属判断的后果不可接受。
     */
    List<AbilityGrantEntity> findByOwnerUserIdInAndAbilityTypeAndAbilityId(
            Collection<String> ownerUserIds, String abilityType, String abilityId);
}
