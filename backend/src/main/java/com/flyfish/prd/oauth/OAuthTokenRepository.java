package com.flyfish.prd.oauth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * OAuth 令牌台账仓储（批次 90 / D112，契约 §87）。
 *
 * ## 两个「必须走索引」的热路径
 *
 * 1. {@link #findByTokenHash} —— **每个 OAuth 令牌请求**都走它（R2 的吊销即时生效）。
 *    走 {@code uq_t_oauth_token_hash} 唯一索引。这是本批新增的唯一一处「每请求多一次查库」，
 *    代价已写在 {@link OAuthTokenEntity} 的类注释里，不要装作没有。
 * 2. {@link #revokeActiveTokensOfAuthorization} / {@link #revokeAllTokensOfClient} ——
 *    解除授权的批量吊销，走 {@code idx_t_oauth_token_auth} / {@code idx_t_oauth_token_client_pk}。
 *
 * ## 为什么吊销写成批量 UPDATE 而不是「查出来逐行 set」
 *
 * 一条授权下可能有很多枚令牌（每次刷新都会新增一枚）。逐行加载成实体会让每次解除都
 * 拉一批行进一级缓存、再逐行发 UPDATE；批量 UPDATE 一条语句就够，且**返回值就是
 * 连带吊销的令牌数**——正好是 {@code T_OAUTH_CONSENT_LOG.revoked_token_count} 要的那个数字，
 * 不需要再单独 count 一次（少一次查询，也不会在并发下数错）。
 */
public interface OAuthTokenRepository extends JpaRepository<OAuthTokenEntity, String> {

    /**
     * 按摘要查令牌——**R2 的落点**。走唯一索引 {@code uq_t_oauth_token_hash}。
     *
     * 令牌原文永远不进库，所以这里只能按摘要查；调用方必须先算
     * {@code OAuthTokenDigests.sha256Hex(rawToken)}。
     */
    Optional<OAuthTokenEntity> findByTokenHash(String tokenHash);

    /** 某条授权下的全部令牌（含已失效）——管理 / 排查用。 */
    List<OAuthTokenEntity> findByAuthorizationPk(String authorizationPk);

    /** 某条授权下某状态的令牌（「我的授权」页显示活跃令牌数）。 */
    List<OAuthTokenEntity> findByAuthorizationPkAndStatus(String authorizationPk, String status);

    /** 活跃令牌数（管理端列表的一列）。 */
    long countByAuthorizationPkAndStatus(String authorizationPk, String status);

    /** 某客户端下的活跃令牌数（管理端列表的一列）。 */
    long countByClientPkAndStatus(String clientPk, String status);

    /**
     * 把**一条授权下全部 ACTIVE 的令牌**置为失效，并返回连带吊销的条数。
     *
     * R2 要求「已签发未过期的 access token 立即失效」：本语句**不看 expires_at**
     * ——已到期的行置成 REVOKED 也无害（它们本来就不可用），而少一个条件能让
     * 「刚好在这一刻到期」的边界不留下漏网的行。
     *
     * 自然的到期不由本语句负责（过期判定按 {@code expires_at} 实时算，不落库）。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OAuthTokenEntity t set t.status = :revokedStatus, t.revokedAt = :now"
            + " where t.authorizationPk = :authorizationPk and t.status = :activeStatus")
    int revokeActiveTokensOfAuthorization(@Param("authorizationPk") String authorizationPk,
                                          @Param("activeStatus") String activeStatus,
                                          @Param("revokedStatus") String revokedStatus,
                                          @Param("now") LocalDateTime now);

    /**
     * 把**一个客户端名下全部 ACTIVE 令牌**置为失效（R4：管理员禁用客户端）。
     *
     * 与上一条分开是因为作用范围不同：这条跨用户，按 {@code client_pk} 批量打掉。
     * 返回条数用于留痕（{@code CLIENT_DISABLED} 那条日志的 {@code revoked_token_count}）。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OAuthTokenEntity t set t.status = :revokedStatus, t.revokedAt = :now"
            + " where t.clientPk = :clientPk and t.status = :activeStatus")
    int revokeAllTokensOfClient(@Param("clientPk") String clientPk,
                                @Param("activeStatus") String activeStatus,
                                @Param("revokedStatus") String revokedStatus,
                                @Param("now") LocalDateTime now);
}
