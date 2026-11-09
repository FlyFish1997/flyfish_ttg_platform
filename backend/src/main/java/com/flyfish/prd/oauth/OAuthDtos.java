package com.flyfish.prd.oauth;

import java.time.LocalDateTime;
import java.util.List;

/**
 * OAuth 授权 / 解除授权接口的传输对象（批次 90 / D112，契约 §87）。
 *
 * 本类只有**出参**：7 个端点没有任何请求体（解除 / 启停都是路径参数驱动的动作，
 * 没有可传的字段），所以这里没有 `*Request`。若将来管理端要加「按时间范围查留痕」，
 * 那也应该先落在 `docs/接口契约.md` 再动手，不要在这里顺手加。
 *
 * 与其它模块同一条纪律：`LocalDateTime` 直接出（Jackson 序列化成
 * `2026-11-09T23:47:31`，与既有各 View 一致），前端不要指望有时区后缀。
 *
 * ## 为什么 `MyAuthorizationView` 带 `revokedAt` / `revokedReason` 之外的字段
 *
 * 「我的授权」页要同时展示**生效中**与**已解除**的行（已解除的行按钮置灰）。
 * 所以状态列必须能区分两种，且解除时间要能显示——否则用户点过一次解除之后，
 * 那一行就只能显示「已解除」，看不出是什么时候解除的。
 */
public final class OAuthDtos {

    private OAuthDtos() {
    }

    /**
     * 「我的授权」一行。
     *
     * @param authorizationId  本系统的授权主键（{@code T_OAUTH_AUTHORIZATION.authorization_pk}）；
     *                         解除单条时就是路径里那个 id
     * @param clientId         第三方可见的 OAuth 客户端标识（排查问题时给前端复制用）
     * @param clientName       客户端显示名（{@code client_name} 为空时退回 {@code client_id}）
     * @param scopes           用户**实际同意**的权限范围（空格分隔的库内值已拆成数组）
     * @param status           {@code ACTIVE} / {@code REVOKED}（字典 {@code OAUTH_AUTHORIZATION_STATUS}）
     * @param grantedAt        授权时间
     * @param lastUsedAt       最近一次用该授权下的令牌调用工具的时间；从未用过为 {@code null}
     * @param revokedAt        解除时间；未解除为 {@code null}
     * @param activeTokenCount 此刻**仍然可用**的 access 令牌数——判据与
     *                         {@link OAuthAuthorizationService#isAccessTokenUsable(String)} 完全相同
     *                         （令牌 ACTIVE 且未过期、所属授权 ACTIVE、所属客户端 ENABLED）。
     *                         刻意不按「令牌行 status = ACTIVE」直接数：自然到期的令牌没有后台任务
     *                         去改状态（kickoff §8 明确不做清理任务），只看行状态会一直虚高。
     */
    public record MyAuthorizationView(
            String authorizationId,
            String clientId,
            String clientName,
            List<String> scopes,
            String status,
            LocalDateTime grantedAt,
            LocalDateTime lastUsedAt,
            LocalDateTime revokedAt,
            int activeTokenCount) {
    }

    /**
     * 解除单条的结果。
     *
     * 已解除的授权再解除一次**不报错**（幂等）：返回的 `status` 仍是 `REVOKED`、
     * `revokedTokenCount` 为 0，且**不会**再写第二条留痕——双击按钮不该在审计里留下两次解除事件。
     *
     * @param authorizationId  被解除的授权主键
     * @param status           处理后的状态（恒为 {@code REVOKED}）
     * @param revokedTokenCount 本次**连带吊销**的令牌数（幂等路径为 0）
     */
    public record RevokeResult(String authorizationId, String status, int revokedTokenCount) {
    }

    /**
     * 「全部解除」的结果。
     *
     * @param revokedAuthorizationCount 本次解除的授权**条数**（不是令牌数）
     * @param revokedTokenCount         这些授权下连带吊销的令牌总数
     */
    public record RevokeAllResult(int revokedAuthorizationCount, int revokedTokenCount) {
    }

    /**
     * 管理端「全部客户端」一行。
     *
     * @param clientId                第三方可见的客户端标识
     * @param clientName              显示名（{@code client_name} 为空时退回 {@code client_id}）
     * @param registeredBy            {@code DYNAMIC} / {@code MANUAL}（字典 {@code OAUTH_CLIENT_SOURCE}）
     * @param status                  {@code ENABLED} / {@code DISABLED}（字典 {@code OAUTH_CLIENT_STATUS}）
     * @param authorizationCount      该客户端的全部授权行数（**含已解除**，即「一共被授权过几次」）
     * @param activeAuthorizationCount 其中仍 {@code ACTIVE} 的条数
     * @param activeTokenCount        名下 `status = ACTIVE` 的令牌数。
     *                                ⚠️ 这一列**只按令牌行状态统计**，不像「我的授权」页那样按
     *                                `expires_at` 实时过滤——{@code OAuthTokenRepository} 没有暴露
     *                                「按客户端列出令牌」的方法（那是 task-5 的文件，本批不改它），
     *                                所以只能拿到 count。它用于管理端观察「禁用有没有打掉令牌」，
     *                                精确的「此刻可用」判据以 {@link OAuthAuthorizationService#isAccessTokenUsable(String)}
     *                                为准。
     * @param createdAt               客户端登记时间
     * @param updatedAt               最后一次修改时间
     */
    public record AdminClientView(
            String clientId,
            String clientName,
            String registeredBy,
            String status,
            long authorizationCount,
            long activeAuthorizationCount,
            long activeTokenCount,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    /**
     * 管理端「同意 / 解除留痕」一行。
     *
     * 留痕里的 {@code clientName} 与 {@code operatorRole} 是**动作发生时的快照**
     * （见 {@code OAuthConsentLogEntity} 类注释），所以这里原样出库内值，
     * 不再去「用当前客户端名覆盖」——那样会把审计证据改错。
     *
     * @param actionType        {@code GRANT} / {@code USER_REVOKE} / {@code ADMIN_REVOKE} / {@code CLIENT_DISABLED}
     * @param authorizationId   关联授权（{@code CLIENT_DISABLED} 的客户端级兜底留痕为 {@code null}）
     * @param clientId          客户端标识（由 {@code client_pk} 反查；客户端行一定还在，不会删除）
     * @param clientName        动作发生时的客户端名快照
     * @param operatorId        操作人 {@code T_USER.user_id}（用户自己解除 = 本人；管理员 = 管理员）
     * @param operatorRole      操作人当时的角色快照
     * @param revokedTokenCount 本次连带吊销的令牌数（{@code GRANT} 为 0）
     * @param clientIp          来源 IP（反代取 {@code X-Forwarded-For} 首个地址）
     * @param userAgent         来源 User-Agent（超 500 已截断）
     * @param createdAt         动作时间
     */
    public record ConsentLogView(
            String actionType,
            String authorizationId,
            String clientId,
            String clientName,
            String operatorId,
            String operatorRole,
            int revokedTokenCount,
            String clientIp,
            String userAgent,
            LocalDateTime createdAt) {
    }
}
