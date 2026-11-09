package com.flyfish.prd.oauth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * OAuth 客户端台账仓储（批次 90 / D112，契约 §87）。
 *
 * 两个查询是**对外行为**，所以写进方法名、不让调用方自己过滤：
 * - {@link #findByClientId}：授权服务器每一步都要按 client_id 反查（SAS 的
 *   {@code RegisteredClientRepository#findByClientId} 直接转调它）；
 * - {@link #findByStatusOrderByCreatedAtDescClientPkAsc}：管理端列表只要「某状态的客户端」。
 */
public interface OAuthClientRepository extends JpaRepository<OAuthClientEntity, String> {

    /**
     * 按 OAuth 客户端标识查（{@code uq_t_oauth_client_client_id} 保证唯一）。
     *
     * ⚠️ 这是**热路径**：每一次 {@code /oauth2/authorize}、{@code /oauth2/token}、
     * 每一次资源侧的令牌校验都会走它。所以它必须走唯一索引，
     * 不要在服务层改成「查全表再筛」。
     */
    Optional<OAuthClientEntity> findByClientId(String clientId);

    /** 管理端列表：按状态取，建得最晚的在前（与其它管理列表一致）。 */
    List<OAuthClientEntity> findByStatusOrderByCreatedAtDescClientPkAsc(String status);

    /** 管理端列表（全部状态）：建得最晚的在前。 */
    List<OAuthClientEntity> findAllByOrderByCreatedAtDescClientPkAsc();

    /** 判重 / 动态注册生成 client_id 时的碰撞检测。 */
    boolean existsByClientId(String clientId);
}
