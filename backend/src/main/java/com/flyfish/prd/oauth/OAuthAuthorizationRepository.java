package com.flyfish.prd.oauth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * OAuth 授权台账仓储（批次 90 / D112，契约 §87）。
 *
 * ## 口径：取「当前有效授权」一律按 {@code status = 'ACTIVE'} 过滤
 *
 * `(user_id, client_pk)` 上**刻意没有唯一约束**（原因见 {@link OAuthAuthorizationEntity}
 * 的类注释与 R5）。所以同一 (user, client) 可能同时有 0 条、1 条或多条 ACTIVE 行：
 * - **0 条** = 还没授权过 / 已解除；
 * - **多条** = 并发的两次授权各建了一行（可接受，两行意思相同）。
 *
 * ⇒ 返回类型是 `List` 的方法**不要**改成 `Optional` / `findFirst`：
 * 「按 (user, client) 取一条」这个假设在本表上不成立。
 */
public interface OAuthAuthorizationRepository extends JpaRepository<OAuthAuthorizationEntity, String> {

    /** 我的授权列表：按授权时间倒序（最近授的在上），主键兜底保证顺序确定。 */
    List<OAuthAuthorizationEntity> findByUserIdOrderByGrantedAtDescAuthorizationPkAsc(String userId);

    /** 我的**生效中**授权（解除全部 / 重新授权前的自查都用它）。 */
    List<OAuthAuthorizationEntity> findByUserIdAndStatus(String userId, String status);

    /**
     * 某个客户端名下**全部用户的**生效中授权——R4（管理员禁用客户端）的查集入口。
     *
     * 返回 `List`：禁用时要把这**每一条**都置 REVOKED 并各自留痕，不是「找一条代表性的」。
     */
    List<OAuthAuthorizationEntity> findByClientPkAndStatus(String clientPk, String status);

    /** 客户端名下全部授权（**含已解除**）——管理端列表要显示「共授权过几次」。 */
    List<OAuthAuthorizationEntity> findByClientPk(String clientPk);

    /** 按 (user, client, status) 取——重新授权前的自查：已经有 ACTIVE 就不用再建。 */
    List<OAuthAuthorizationEntity> findByUserIdAndClientPkAndStatus(String userId, String clientPk, String status);

    /**
     * 「这一条授权是不是这个用户的」——单个解除的归属校验。
     *
     * 不用 {@code findById} 再在内存里比 {@code userId}：那样调用方有两个分支要写，
     * 而「不是我的」必须给 `40302`（不是 404），把判定收进一个查询更难写错。
     */
    Optional<OAuthAuthorizationEntity> findByAuthorizationPkAndUserId(String authorizationPk, String userId);

    /** 统计某客户端的授权数（管理端列表的一列）。 */
    long countByClientPk(String clientPk);

    /** 统计某客户端某状态的授权数（管理端列表要区分「还剩几条生效」）。 */
    long countByClientPkAndStatus(String clientPk, String status);

    /** 统计我的某状态授权数（「我的授权」页头部的数字）。 */
    long countByUserIdAndStatus(String userId, String status);
}
