package com.flyfish.prd.oauth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * OAuth 同意 / 解除留痕仓储（批次 90 / D112，契约 §87）。
 *
 * ## ⚠️ 只增不改不删：本接口刻意只暴露「读」与 `save`（新增）
 *
 * 没有 update 派生方法、没有 delete 派生方法、也没有任何服务层代码调用
 * `delete*` / `save` 覆盖既有行——留痕是审计证据，一旦能被改写就不算证据
 * （与 {@code T_OPERATION_LOG} 同一条纪律：「本批只写不读」当初也是同源考虑）。
 *
 * 管理端查询按时间倒序：最近发生的在上，是排查时的自然顺序。
 */
public interface OAuthConsentLogRepository extends JpaRepository<OAuthConsentLogEntity, String> {

    /** 全部留痕，最近的在最前。 */
    List<OAuthConsentLogEntity> findAllByOrderByCreatedAtDescConsentLogPkAsc();

    /** 按客户端筛。 */
    List<OAuthConsentLogEntity> findByClientPkOrderByCreatedAtDescConsentLogPkAsc(String clientPk);

    /** 按操作人筛。 */
    List<OAuthConsentLogEntity> findByOperatorIdOrderByCreatedAtDescConsentLogPkAsc(String operatorId);

    /** 按动作筛（{@code GRANT} / {@code USER_REVOKE} / …）。 */
    List<OAuthConsentLogEntity> findByActionTypeOrderByCreatedAtDescConsentLogPkAsc(String actionType);

    /** 按客户端 + 动作筛。 */
    List<OAuthConsentLogEntity> findByClientPkAndActionTypeOrderByCreatedAtDescConsentLogPkAsc(
            String clientPk, String actionType);

    /** 某条授权的全部留痕（审计单条授权的完整历史）。 */
    List<OAuthConsentLogEntity> findByAuthorizationPkOrderByCreatedAtDescConsentLogPkAsc(String authorizationPk);
}
