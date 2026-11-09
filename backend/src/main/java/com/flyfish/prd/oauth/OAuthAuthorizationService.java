package com.flyfish.prd.oauth;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * OAuth 授权台账与**解除授权**的唯一实现（批次 90 / D112，契约 §87）。
 *
 * 本类同时承担三份互相咬合的职责，不能拆开写（拆开就会出现「谁先写哪行」的竞态）：
 *
 * 1. **令牌登记缝**（{@link OAuthTokenRecorder}）：SAS 每签出一枚 access / refresh 令牌，
 *    回调到 {@link #record} 落 {@code T_OAUTH_AUTHORIZATION} + {@code T_OAUTH_TOKEN}。
 *    这是「这枚令牌属于哪条授权」的唯一写入点，也是 R1 的拦截点（见下）。
 * 2. **解除授权**：用户自助 / 管理员禁用客户端 —— {@link #revokeMyAuthorization} /
 *    {@link #revokeAllMyAuthorizations} / {@link #disableClient}。
 * 3. **令牌是否仍可用**的判定：{@link #isAccessTokenUsable(String)} 供 `/mcp` 侧鉴权调用（R2）。
 *
 * ## 「解除授权」= 三件事同时发生（同一事务，缺一不算）
 *
 * 1. {@code T_OAUTH_AUTHORIZATION.status} → {@code REVOKED} 且写 {@code revoked_at}；
 * 2. 该授权下**全部 ACTIVE** 的 {@code T_OAUTH_TOKEN} → {@code REVOKED} 且写 {@code revoked_at}，
 *    并统计条数（批量 UPDATE 的返回值，见 {@code OAuthTokenRepository}）；
 * 3. 写一条 {@code T_OAUTH_CONSENT_LOG}（动作 / 操作人 / 角色 / IP / UA / 连带吊销令牌数）。
 *
 * **任何一行都不物理删除**：解除授权是安全事件，谁在何时从哪个 IP 解除了什么必须留得下来
 * （kickoff §5 末段）。重新授权会新建一条授权行，旧的 REVOKED 行保留（R5）。
 *
 * ## R1~R5 各自落在哪里（测试逐条盯这五行）
 *
 * | # | 性质 | 落点 |
 * |---|---|---|
 * | R1 | 解除后 refresh token 不能再换新令牌 | {@link #record}：签发（含刷新）前按 {@code authorization_pk} 回查本表，非 ACTIVE → 抛 {@code invalid_grant}；刷新令牌的授权行不存在同样抛 |
 * | R2 | 解除后已签发未过期的 access token 立即失效 | {@link #isAccessTokenUsable}：**查库**判令牌行 + 所属授权行（JWT 签名验不过这一关，见该方法注释） |
 * | R3 | 只影响这一条授权 | 解除一律按 **authorization_pk** 粒度操作；{@link #revokeMyAuthorization} 先按 (authorization_pk, user_id) 取行，绝不按 (user, client) 批量误伤 |
 * | R4 | 管理员禁用客户端 → 全部用户的授权一并解除 | {@link #disableClient}：按 {@code client_pk} 取全部 ACTIVE 授权逐条解除 + 客户端级兜底吊销残留令牌 |
 * | R5 | 重新授权新建一条授权行，旧的保留 | {@link #record} 在「授权行不存在」时新建；授权行主键 = 协议侧授权 id 去横杠（见 {@link #authorizationPkOf}），重新授权是新 id 即新行，旧行必然保留 |
 *
 * ## ⚠️ 本表的授权主键为什么是「协议侧授权 id 去横杠」
 *
 * SAS 的官方表 {@code oauth2_authorization} 每次走一遍 {@code /oauth2/authorize} 都会生成
 * 一个**新的** UUID 作为授权 id；而我们的表 {@code authorization_pk} 是 varchar(32)。
 * 去掉 UUID 的 4 个横杠正好 32 位，且**可逆**（32 位 → 8-4-4-4-12 能还原），
 * 于是它同时是一把「两边同一条授权」的钥匙：
 *
 * - 令牌登记时按它找 / 建本表的授权行（一次主键查询）；
 * - 刷新令牌换新令牌时按它回查授权状态 → R1 不需要再额外存一列协议 id；
 * - 重新授权时协议 id 是新的，本表自然**新建**一行 → R5 不需要特判。
 *
 * 代价：这隐含「SAS 的授权 id 是随机 UUID」这一条假设（{@code OAuth2Authorization.Builder#build}
 * 实测就是 {@code UUID.randomUUID().toString()}）。所以 {@link #authorizationPkOf} 里对格式做了
 * **硬校验**：升级 SAS 后若 id 形态变了，第一次签发就会抛异常、立刻能被集成测试发现，
 * 而不是悄悄把两条授权写成同一条。
 *
 * ## 为什么 R1 的拦截点在「令牌生成出口」而不是授权码 / 刷新令牌校验前
 *
 * 解除授权后，官方表 {@code oauth2_authorization} 里那行协议状态**仍然存在**（本批按
 * {@code OAuthPersistenceConfig} 的划界不碰官方表），所以 SAS 自己仍会放行刷新令牌。
 * 本类唯一能拿到协议上下文的地方就是令牌生成出口（{@link OAuthTokenRecorder}），
 * 在那里抛 {@code OAuth2AuthenticationException(new OAuth2Error("invalid_grant"))}
 * 会被 {@code OAuth2TokenEndpointFilter} 原样翻成 HTTP 400 + {@code invalid_grant}
 * （实测 7.1.2 的 {@code OAuth2ErrorAuthenticationFailureHandler} 按 {@code getError()} 写响应体），
 * 且发生在 SAS 保存协议状态之前 —— 不会出现「拒了但库里多了一行」。
 */
@Service
public class OAuthAuthorizationService implements OAuthTokenRecorder {

    private static final Logger log = LoggerFactory.getLogger(OAuthAuthorizationService.class);

    /** {@code T_OAUTH_CONSENT_LOG.client_ip} 是 varchar(64)。 */
    private static final int CLIENT_IP_MAX_LENGTH = 64;

    /** {@code T_OAUTH_CONSENT_LOG.user_agent} 是 varchar(500)。 */
    private static final int USER_AGENT_MAX_LENGTH = 500;

    /** {@code T_OAUTH_CONSENT_LOG.operator_role} 是 varchar(64)。 */
    private static final int OPERATOR_ROLE_MAX_LENGTH = 64;

    private final OAuthClientRepository clients;
    private final OAuthAuthorizationRepository authorizations;
    private final OAuthTokenRepository tokens;
    private final OAuthConsentLogRepository consentLogs;
    private final UserRepository users;

    public OAuthAuthorizationService(OAuthClientRepository clients,
                                     OAuthAuthorizationRepository authorizations,
                                     OAuthTokenRepository tokens,
                                     OAuthConsentLogRepository consentLogs,
                                     UserRepository users) {
        this.clients = clients;
        this.authorizations = authorizations;
        this.tokens = tokens;
        this.consentLogs = consentLogs;
        this.users = users;
    }

    // ======================================================================
    // 一、令牌登记缝（含 R1 拦截 + R5 新建授权行）
    // ======================================================================

    /**
     * 登记一枚刚签发的令牌；顺带在「该授权第一次签发令牌」时新建授权行并留 {@code GRANT} 痕。
     *
     * 本方法由 {@code OAuthServerConfig#oauth2TokenGenerator} 的装饰器在 SAS 内同步调用，
     * 所以**抛异常会让整次令牌签发失败**——这是刻意的：
     * - 授权已解除（R1）→ 抛 {@code invalid_grant}，客户端拿到标准错误；
     * - 授权行缺失且是刷新 → 抛 {@code invalid_grant}（无法证明它还有效）；
     * - 数据库 / 账号异常 → 让签发失败（宁可拿不到令牌，也不要「签出去了但库里没有记录」，
     *   那样 R2 就永远吊销不掉它）。
     *
     * ## 为什么 `GRANT` 留痕落在这一刻
     *
     * 同意动作发生在 {@code /oauth2/authorize} 的 POST 里，而 SAS 没有给外部留「用户刚同意」的
     * 回调缝（官方同意服务是 task-5 装配的 {@code JdbcOAuth2AuthorizationConsentService}，
     * 本批不改它）。令牌生成出口是唯一能同时拿到**协议授权 id + 用户身份 + 最终 scope** 的位置，
     * 所以授权行与 GRANT 留痕都落在这里。两者之间最多隔一个授权码 TTL（5 分钟），
     * 对审计口径无实质影响；但**代价**是：用户同意了却始终没换令牌时，本表不会出现授权行
     * （没有令牌可吊销，也不存在「还能不能再刷新」的问题）。
     */
    @Override
    @Transactional
    public void record(OAuth2TokenContext context, OAuth2Token token) {
        if (context == null || token == null) {
            throw new IllegalStateException(
                    "OAuthTokenRecorder 收到空上下文 / 空令牌：无法登记令牌，宁可签发失败也不能让库上没有记录");
        }
        String tokenType = tokenTypeOf(context.getTokenType());
        if (tokenType == null) {
            // ID_TOKEN / 未知类型：本批不启用 OIDC，T_OAUTH_TOKEN 只登记 access / refresh。
            return;
        }
        String tokenHash = OAuthTokenDigests.sha256Hex(token.getTokenValue());
        if (tokenHash == null || tokenHash.isBlank()) {
            throw new IllegalStateException("令牌原文为空，无法计算摘要（T_OAUTH_TOKEN 只存摘要，绝不存原文）");
        }

        OAuth2Authorization protocolAuthorization = context.getAuthorization();
        if (protocolAuthorization == null) {
            throw new IllegalStateException(
                    "令牌上下文里没有协议侧授权记录（OAuth2Authorization）：无法把这枚令牌挂到某一条授权上");
        }
        String authorizationPk = authorizationPkOf(protocolAuthorization.getId());
        AuthorizationGrantType grantType = context.getAuthorizationGrantType();
        boolean refreshing = grantType != null && AuthorizationGrantType.REFRESH_TOKEN.equals(grantType);

        OAuthAuthorizationEntity authorization = authorizations.findById(authorizationPk).orElse(null);
        if (authorization == null) {
            if (refreshing) {
                // R1 的一半：刷新令牌对应的本表授权行不存在，说明这条授权从未登记成功或被清理过，
                // 无法证明它仍然有效 → 按无效授权处理，不发新令牌。
                throw invalidGrant("刷新令牌所属的授权记录不存在，不能再换新令牌");
            }
            // R5 的一半：这是「该协议授权第一次签发令牌」→ 新建一条 ACTIVE 授权行。
            // 重新授权会带来新的协议授权 id → 这里必然是另一行，旧的 REVOKED 行原样保留。
            authorization = createAuthorization(context, protocolAuthorization, authorizationPk);
        } else if (!authorization.isActive()) {
            // R1 的核心：授权已解除（用户自助 / 管理员禁用客户端级联）→ 授权码与刷新令牌都不能再换令牌。
            // 授权码是在解除**之前**签发的也照拒：状态的权威判据是本表，不是官方表里的协议状态。
            throw invalidGrant("这条授权已被解除，不能再签发新令牌");
        }

        recordToken(context, token, tokenType, tokenHash, authorization);
    }

    /**
     * 新建授权行 + 写 {@code GRANT} 留痕（R5 的新建侧；具体理由见 {@link #record}）。
     *
     * 身份取 {@code context.getPrincipal().getName()}（= 登录名）而不是协议侧那串 id：
     * 本系统全库的 {@code user_id} 是程序生成的 32 位主键，登录名与它是两回事
     * （与 {@code OAuthServerConfig#audienceCustomizer} 同一条做法）。
     */
    private OAuthAuthorizationEntity createAuthorization(OAuth2TokenContext context,
                                                         OAuth2Authorization protocolAuthorization,
                                                         String authorizationPk) {
        UserEntity user = requireUser(principalNameOf(context, protocolAuthorization));
        String clientPk = context.getRegisteredClient() == null ? null : context.getRegisteredClient().getId();
        if (clientPk == null || clientPk.isBlank()) {
            throw new IllegalStateException("令牌上下文里没有客户端（RegisteredClient），无法登记授权");
        }
        LocalDateTime now = LocalDateTime.now();
        OAuthAuthorizationEntity created = new OAuthAuthorizationEntity();
        created.setAuthorizationPk(authorizationPk);
        created.setClientPk(clientPk);
        created.setUserId(user.getUserId());
        created.setScopes(joinScopes(context.getAuthorizedScopes()));
        created.setStatus(OAuthStatuses.AUTHORIZATION_ACTIVE);
        created.setGrantedAt(now);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        authorizations.save(created);

        OAuthClientEntity client = clients.findById(clientPk).orElse(null);
        writeConsentLog(OAuthStatuses.ACTION_GRANT, authorizationPk, clientPk, displayClientName(client),
                user.getUserId(), user.getUserType(), 0, now);
        log.debug("登记 OAuth 授权：authorizationPk={}，clientPk={}，userId={}", authorizationPk, clientPk, user.getUserId());
        return created;
    }

    /**
     * 把令牌行写入 {@code T_OAUTH_TOKEN}（只存摘要）。
     *
     * 幂等：同一摘要已存在就直接返回。正常链路里不会重复（refresh 不轮换时不再生成新 refresh），
     * 但回调是在 SAS 的请求线程里同步跑的，多一层幂等比「主键 / 唯一索引撞了抛异常」更好查。
     */
    private void recordToken(OAuth2TokenContext context, OAuth2Token token, String tokenType,
                             String tokenHash, OAuthAuthorizationEntity authorization) {
        if (tokens.findByTokenHash(tokenHash).isPresent()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        OAuthTokenEntity row = new OAuthTokenEntity();
        row.setTokenPk(newId());
        row.setTokenHash(tokenHash);
        row.setTokenType(tokenType);
        row.setAuthorizationPk(authorization.getAuthorizationPk());
        row.setUserId(authorization.getUserId());
        row.setClientPk(authorization.getClientPk());
        String scopes = joinScopes(context.getAuthorizedScopes());
        // 令牌的 scope 取「这一次实际授权的范围」；上下文没给时退回授权行上的那一份（不丢权限也不放大）
        row.setScopes(scopes == null ? authorization.getScopes() : scopes);
        row.setStatus(OAuthStatuses.TOKEN_ACTIVE);
        row.setIssuedAt(toLocalDateTime(token.getIssuedAt(), now));
        row.setExpiresAt(toLocalDateTime(token.getExpiresAt(), null));
        row.setCreatedAt(now);
        tokens.save(row);
    }

    // ======================================================================
    // 二、R2 的判定入口（/mcp 侧鉴权调用）
    // ======================================================================

    /**
     * 令牌摘要是否仍有效：存在且 ACTIVE 且未过期，且所属授权 ACTIVE 且所属客户端 ENABLED。
     *
     * ## ⚠️ 这一条**必须查库**，不能只信 JWT 签名
     *
     * JWT 之所以能通过验签，只证明「这枚令牌确实是我们签发的、且 {@code exp} 还没到」。
     * 它**不可能**证明「签发之后我们有没有撤销它」——撤销是签发之后才发生的事件，
     * 而 JWT 是自包含的、签完就不再变化。所以 R2（解除授权后已签发未过期的 access token
     * **立即失效**，不等它自然到期）只有一条路：每次请求拿令牌摘要回查本表的状态。
     *
     * 三层缺一不可：
     * 1. 令牌行：{@code status = ACTIVE} 且 {@code expires_at} 未到（权威到期判据在库里，
     *    不依赖 JWT 的 {@code exp}，见 {@link OAuthTokenEntity}）；
     * 2. 授权行：{@code status = ACTIVE}——否则「只吊销了令牌行、授权仍 ACTIVE」这类中间态会漏放行；
     * 3. 客户端行：{@code status = ENABLED}——R4 里客户端被禁用后，即使有令牌行状态没来得及改，
     *    也必须立刻不可用（这是 R4 的最后一道保险）。
     *
     * ## 代价（写在明处，不装作没有）
     *
     * 每个 OAuth 令牌请求多 1~3 次按主键 / 唯一索引的查询（令牌 → 授权 → 客户端）。
     * 与既有 {@code T_USER.token_version} 那次「每请求一次查库」同级；这是「可即时吊销」
     * 必然的代价，无状态 JWT 换不来。查询全部走索引，没有全表扫描。
     *
     * @param tokenDigest 令牌原文的 SHA-256 十六进制摘要（{@link OAuthTokenDigests#sha256Hex}），
     *                    **不是**令牌原文，也不是 JWT 的 {@code jti}
     * @return 仅当三层都通过时为 {@code true}
     */
    @Transactional(readOnly = true)
    public boolean isAccessTokenUsable(String tokenDigest) {
        if (tokenDigest == null || tokenDigest.isBlank()) {
            return false;
        }
        OAuthTokenEntity token = tokens.findByTokenHash(tokenDigest).orElse(null);
        if (token == null) {
            return false;
        }
        // refresh token 不能当 access token 用（它本来就不该出现在 Authorization: Bearer 里）
        if (!OAuthStatuses.TOKEN_TYPE_ACCESS.equals(token.getTokenType())) {
            return false;
        }
        if (!token.isUsableAt(LocalDateTime.now())) {
            return false;
        }
        if (token.getAuthorizationPk() == null) {
            return false;
        }
        OAuthAuthorizationEntity authorization = authorizations.findById(token.getAuthorizationPk()).orElse(null);
        if (authorization == null || !authorization.isActive()) {
            return false;
        }
        if (authorization.getClientPk() == null) {
            return false;
        }
        OAuthClientEntity client = clients.findById(authorization.getClientPk()).orElse(null);
        return client != null && client.isEnabled();
    }

    /**
     * 把「这枚令牌所属授权」的 {@code last_used_at} 推到此刻。
     *
     * 供 `/mcp` 侧在**一次工具调用成功之后**调用（鉴权通过 ≠ 用过工具，所以没有放进
     * {@link #isAccessTokenUsable}——那会让每个请求都写库，也会让「读」方法偷偷写）。
     * 「我的授权」页的「最近使用时间」与「长期不用的授权」都依赖它。
     *
     * 幂等且宽容：令牌不存在 / 授权已解除时什么都不做并返回 {@code false}，绝不因为
     * 「更新时间失败」把一次已经成功的工具调用变成失败。
     */
    @Transactional
    public boolean markAuthorizationUsed(String tokenDigest) {
        if (tokenDigest == null || tokenDigest.isBlank()) {
            return false;
        }
        OAuthTokenEntity token = tokens.findByTokenHash(tokenDigest).orElse(null);
        if (token == null || token.getAuthorizationPk() == null) {
            return false;
        }
        OAuthAuthorizationEntity authorization = authorizations.findById(token.getAuthorizationPk()).orElse(null);
        if (authorization == null || !authorization.isActive()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        authorization.setLastUsedAt(now);
        authorization.setUpdatedAt(now);
        authorizations.save(authorization);
        return true;
    }

    // ======================================================================
    // 三、用户自助
    // ======================================================================

    /**
     * 「我的授权」列表：**含已解除的行**（前端要让已解除的行置灰），按授权时间倒序。
     *
     * 每行的 {@code activeTokenCount} 走与鉴权完全相同的判据
     * （{@link #isAccessTokenUsable}），所以这一列与「这枚令牌现在还能不能调工具」
     * 不会出现两个口径——这也是本类**自己**使用 R2 判定的地方（不是只在 `/mcp` 侧用）。
     */
    @Transactional(readOnly = true)
    public List<OAuthDtos.MyAuthorizationView> listMyAuthorizations(String userId) {
        List<OAuthAuthorizationEntity> rows =
                authorizations.findByUserIdOrderByGrantedAtDescAuthorizationPkAsc(userId);
        Map<String, OAuthClientEntity> clientByPk = loadClients(rows.stream()
                .map(OAuthAuthorizationEntity::getClientPk)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        List<OAuthDtos.MyAuthorizationView> views = new ArrayList<>(rows.size());
        for (OAuthAuthorizationEntity row : rows) {
            OAuthClientEntity client = clientByPk.get(row.getClientPk());
            views.add(new OAuthDtos.MyAuthorizationView(
                    row.getAuthorizationPk(),
                    client == null ? null : client.getClientId(),
                    displayClientName(client),
                    splitScopes(row.getScopes()),
                    row.getStatus(),
                    row.getGrantedAt(),
                    row.getLastUsedAt(),
                    row.getRevokedAt(),
                    countUsableAccessTokens(row.getAuthorizationPk())));
        }
        return views;
    }

    /**
     * 解除自己的一条授权（R3：只动这一条）。
     *
     * **归属校验用 (authorization_pk, user_id) 一次查询完成**：查不到时统一报 {@code 40302}
     * （不是 {@code 40400}、更不是 {@code 40300}）——
     * - 报 40300 会让用户以为「我角色不对」，而这件事与角色无关；
     * - 报 404 会提供一条「这个 id 存不存在」的探测通道（与全库「不承认它存在」的口径相反）。
     *
     * 已解除的再解除一次是**幂等**的：不改状态、不写第二条留痕、返回 0 枚吊销令牌。
     *
     * @param operatorRole 操作人角色快照（调用方传 {@code CurrentUser.type()}，与权限判定同源）
     */
    @Transactional
    public OAuthDtos.RevokeResult revokeMyAuthorization(String userId, String authorizationId, String operatorRole) {
        OAuthAuthorizationEntity row = authorizations.findByAuthorizationPkAndUserId(authorizationId, userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_OWNER,
                        "无权解除这条授权（40302）：它不存在，或不属于你。只能解除自己的授权"));
        if (!row.isActive()) {
            return new OAuthDtos.RevokeResult(row.getAuthorizationPk(), row.getStatus(), 0);
        }
        int revokedTokens = revokeAuthorization(row, OAuthStatuses.ACTION_USER_REVOKE, userId,
                operatorRole, LocalDateTime.now());
        return new OAuthDtos.RevokeResult(row.getAuthorizationPk(), OAuthStatuses.AUTHORIZATION_REVOKED,
                revokedTokens);
    }

    /**
     * 解除我的**全部生效中**授权。
     *
     * 逐条走与单条解除**同一个** {@link #revokeAuthorization}：所以每条都会单独留痕、
     * 单独统计连带吊销令牌数，而不是合成一条「批量」记录——审计要能回答「哪一条授权、
     * 连带打掉了多少令牌」。
     *
     * @return 解除的**授权条数**与连带吊销的令牌总数
     */
    @Transactional
    public OAuthDtos.RevokeAllResult revokeAllMyAuthorizations(String userId, String operatorRole) {
        List<OAuthAuthorizationEntity> activeRows =
                authorizations.findByUserIdAndStatus(userId, OAuthStatuses.AUTHORIZATION_ACTIVE);
        LocalDateTime now = LocalDateTime.now();
        int revokedAuthorizations = 0;
        int revokedTokens = 0;
        for (OAuthAuthorizationEntity row : activeRows) {
            if (!row.isActive()) {
                // 查集之后被并发改掉了：跳过（事务里状态以行为准，不硬改）
                continue;
            }
            revokedTokens += revokeAuthorization(row, OAuthStatuses.ACTION_USER_REVOKE, userId, operatorRole, now);
            revokedAuthorizations++;
        }
        return new OAuthDtos.RevokeAllResult(revokedAuthorizations, revokedTokens);
    }

    // ======================================================================
    // 四、管理员管控
    // ======================================================================

    /** 管理端客户端列表（全部状态，建得最晚的在前）。 */
    @Transactional(readOnly = true)
    public List<OAuthDtos.AdminClientView> listClients() {
        return clients.findAllByOrderByCreatedAtDescClientPkAsc().stream()
                .map(this::adminViewOf)
                .toList();
    }

    /**
     * 禁用客户端（R4 的落点）：**该客户端名下全部用户的授权一并解除 + 全部令牌吊销**。
     *
     * 判序（顺序不能换）：
     * 1. 先把客户端置 {@code DISABLED} 并保存——这样即使后面级联过程中出错回滚，
     *    也不会出现「令牌已被吊销、客户端却还是启用」的中间态（整个方法同一事务，要么全成要么全不成）；
     * 2. 按 {@code client_pk} 取**全部 ACTIVE 授权**逐条解除（每条写一条 {@code CLIENT_DISABLED} 留痕）；
     * 3. 兜底再按 {@code client_pk} 扫一遍仍 ACTIVE 的令牌——可能有一枚令牌挂在已解除的授权下
     *    （例如手工造的数据 / 历史中间态），它同样必须立刻失效。
     *
     * 已禁用时重复调用是幂等的：不会再产生留痕。
     *
     * ⚠️ 禁用后 SAS 的 {@code RegisteredClientRepository} 直接查不到这个客户端
     * （见 {@code OAuthPersistenceConfig} 的 {@code findByClientId} 过滤器），所以连
     * 「刷新令牌换新令牌」都会在进入本类之前就被拒——本方法负责的是**已经签出去的令牌**与**存量授权行**。
     */
    @Transactional
    public OAuthDtos.AdminClientView disableClient(String clientId, String operatorId, String operatorRole) {
        OAuthClientEntity client = requireClient(clientId);
        LocalDateTime now = LocalDateTime.now();
        boolean alreadyDisabled = !client.isEnabled();
        client.setStatus(OAuthStatuses.CLIENT_DISABLED);
        client.setUpdatedAt(now);
        clients.save(client);

        if (!alreadyDisabled) {
            int revokedAuthorizations = 0;
            int revokedTokens = 0;
            List<OAuthAuthorizationEntity> activeRows = authorizations
                    .findByClientPkAndStatus(client.getClientPk(), OAuthStatuses.AUTHORIZATION_ACTIVE);
            for (OAuthAuthorizationEntity row : activeRows) {
                if (!row.isActive()) {
                    continue;
                }
                revokedTokens += revokeAuthorization(row, OAuthStatuses.ACTION_CLIENT_DISABLED,
                        operatorId, operatorRole, now);
                revokedAuthorizations++;
            }
            int strayTokens = tokens.revokeAllTokensOfClient(client.getClientPk(),
                    OAuthStatuses.TOKEN_ACTIVE, OAuthStatuses.TOKEN_REVOKED, now);
            if (strayTokens > 0) {
                // 客户端级兜底留痕：这些令牌不属于上面任何一条 ACTIVE 授权（否则已被逐条统计过），
                // 单独记一条带 client_pk、不带 authorization_pk 的记录，审计时才数得平。
                writeConsentLog(OAuthStatuses.ACTION_CLIENT_DISABLED, null, client.getClientPk(),
                        displayClientName(client), operatorId, operatorRole, strayTokens, now);
                revokedTokens += strayTokens;
            }
            log.info("禁用 OAuth 客户端：clientId={}，级联解除授权 {} 条、吊销令牌 {} 枚，操作人 {}({})",
                    clientId, revokedAuthorizations, revokedTokens, operatorId, operatorRole);
        }
        return adminViewOf(client);
    }

    /**
     * 恢复启用客户端。
     *
     * **不恢复已解除的授权**：用户在禁用期间被级联解除的那些授权必须**重新走一遍授权流程**
     * （kickoff §4.4 明文）。这里只把客户端行改回 {@code ENABLED}，碰都不碰授权行与令牌行——
     * 「禁用 → 启用」不是一次可逆操作，它是「先全部作废，再重新授权」。
     */
    @Transactional
    public OAuthDtos.AdminClientView enableClient(String clientId) {
        OAuthClientEntity client = requireClient(clientId);
        client.setStatus(OAuthStatuses.CLIENT_ENABLED);
        client.setUpdatedAt(LocalDateTime.now());
        clients.save(client);
        return adminViewOf(client);
    }

    /**
     * 管理端留痕查询：可按 {@code clientId} / {@code operatorId} / {@code actionType} 任意组合筛，
     * 一律按时间倒序。
     *
     * 过滤策略：能用仓储的派生查询就用（避免把整表拉进内存），剩下没被查询覆盖的条件再在内存里筛。
     * `clientId` 是第三方可见的标识，库内留痕只存 {@code client_pk}，所以先反查；
     * **未知的 clientId 直接返回空**——客户端行只增不删（禁用也是改状态），
     * 所以「查不到客户端」等于「不可能有属于它的留痕」。
     */
    @Transactional(readOnly = true)
    public List<OAuthDtos.ConsentLogView> listConsentLogs(String clientId, String operatorId, String actionType) {
        String operator = hasText(operatorId) ? operatorId.trim() : null;
        String action = hasText(actionType) ? actionType.trim() : null;
        String clientPk = null;
        if (hasText(clientId)) {
            clientPk = clients.findByClientId(clientId.trim())
                    .map(OAuthClientEntity::getClientPk)
                    .orElse(null);
            if (clientPk == null) {
                return List.of();
            }
        }

        List<OAuthConsentLogEntity> rows;
        if (clientPk != null && action != null) {
            rows = consentLogs.findByClientPkAndActionTypeOrderByCreatedAtDescConsentLogPkAsc(clientPk, action);
        } else if (clientPk != null) {
            rows = consentLogs.findByClientPkOrderByCreatedAtDescConsentLogPkAsc(clientPk);
        } else if (operator != null) {
            rows = consentLogs.findByOperatorIdOrderByCreatedAtDescConsentLogPkAsc(operator);
        } else if (action != null) {
            rows = consentLogs.findByActionTypeOrderByCreatedAtDescConsentLogPkAsc(action);
        } else {
            rows = consentLogs.findAllByOrderByCreatedAtDescConsentLogPkAsc();
        }

        // 补上查询没覆盖的两个条件（组合筛时最多只剩一个没覆盖，这里统一写全，读起来只有一处）
        List<OAuthConsentLogEntity> filtered = rows.stream()
                .filter(row -> operator == null || operator.equals(row.getOperatorId()))
                .filter(row -> action == null || action.equals(row.getActionType()))
                .toList();
        Map<String, OAuthClientEntity> clientByPk = loadClients(filtered.stream()
                .map(OAuthConsentLogEntity::getClientPk)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        List<OAuthDtos.ConsentLogView> views = new ArrayList<>(filtered.size());
        for (OAuthConsentLogEntity row : filtered) {
            OAuthClientEntity client = clientByPk.get(row.getClientPk());
            views.add(new OAuthDtos.ConsentLogView(
                    row.getActionType(),
                    row.getAuthorizationPk(),
                    client == null ? null : client.getClientId(),
                    row.getClientName() != null ? row.getClientName() : displayClientName(client),
                    row.getOperatorId(),
                    row.getOperatorRole(),
                    row.getRevokedTokenCount() == null ? 0 : row.getRevokedTokenCount(),
                    row.getClientIp(),
                    row.getUserAgent(),
                    row.getCreatedAt()));
        }
        return views;
    }

    // ======================================================================
    // 五、解除授权的唯一实现（三件事在同一处，禁止在别处再写一遍）
    // ======================================================================

    /**
     * 解除**一条**授权：改授权行状态 + 批量吊销其下令牌 + 留痕，三步在调用方的事务里一起提交。
     *
     * 调用方必须保证 `row` 是通过本仓储取出来的、且已确认属于目标用户（单条解除）或
     * 属于被禁用的客户端（R4）——本方法只做「状态转换」，不再做归属校验（避免两套判据）。
     *
     * @return 连带吊销的令牌数（用于留痕 {@code revoked_token_count} 与接口返回值）
     */
    private int revokeAuthorization(OAuthAuthorizationEntity row, String actionType, String operatorId,
                                    String operatorRole, LocalDateTime now) {
        row.setStatus(OAuthStatuses.AUTHORIZATION_REVOKED);
        row.setRevokedAt(now);
        row.setUpdatedAt(now);
        authorizations.save(row);

        int revokedTokens = tokens.revokeActiveTokensOfAuthorization(
                row.getAuthorizationPk(),
                OAuthStatuses.TOKEN_ACTIVE,
                OAuthStatuses.TOKEN_REVOKED,
                now);

        OAuthClientEntity client = row.getClientPk() == null ? null : clients.findById(row.getClientPk()).orElse(null);
        writeConsentLog(actionType, row.getAuthorizationPk(), row.getClientPk(), displayClientName(client),
                operatorId, operatorRole, revokedTokens, now);
        return revokedTokens;
    }

    /**
     * 写一条留痕（**只增不改不删**）。
     *
     * IP / UA 从当前请求取（{@code X-Forwarded-For} 首个地址优先，因为它才是真实客户端地址；
     * 反代后面 {@code remoteAddr} 永远是对端反代）。取不到请求上下文（如将来的后台任务）时留空，
     * 不伪造。
     */
    private void writeConsentLog(String actionType, String authorizationPk, String clientPk, String clientName,
                                 String operatorId, String operatorRole, int revokedTokenCount, LocalDateTime now) {
        OAuthConsentLogEntity entry = new OAuthConsentLogEntity();
        entry.setConsentLogPk(newId());
        entry.setActionType(actionType);
        entry.setAuthorizationPk(authorizationPk);
        entry.setClientPk(clientPk);
        entry.setClientName(clientName);
        entry.setOperatorId(operatorId);
        entry.setOperatorRole(truncate(operatorRole, OPERATOR_ROLE_MAX_LENGTH));
        entry.setRevokedTokenCount(revokedTokenCount);
        HttpServletRequest request = currentRequest();
        entry.setClientIp(truncate(clientIpOf(request), CLIENT_IP_MAX_LENGTH));
        entry.setUserAgent(truncate(userAgentOf(request), USER_AGENT_MAX_LENGTH));
        entry.setCreatedAt(now);
        consentLogs.save(entry);
    }

    // ======================================================================
    // 六、内部小工具
    // ======================================================================

    /**
     * 本类自己使用 R2 判据的地方：「我的授权」每行的活跃令牌数（见 {@link #listMyAuthorizations}）。
     *
     * ## 为什么先用「行状态 + 到期时间」筛一遍，再逐枚调 {@link #isAccessTokenUsable}
     *
     * 授权行可能存活很久（refresh 30 天滑动），而每刷新一次就多一枚 access 令牌行；
     * 自然到期的行**不会**被改成 REVOKED（kickoff §8 明确不做清理任务），它们会一直是 ACTIVE。
     * 所以先按 {@code status = ACTIVE} 取，再在内存里用 {@code expires_at} 筛掉已到期的，
     * 这样通常只剩**一枚**候选（当前那枚 15 分钟的 access），逐枚查库的成本可以忽略；
     * 判据本身仍完全走 {@link #isAccessTokenUsable}——「管理页显示还能用几枚」与
     * 「/mcp 真的放不放行」必须只有一个口径。
     */
    private int countUsableAccessTokens(String authorizationPk) {
        LocalDateTime now = LocalDateTime.now();
        int usable = 0;
        for (OAuthTokenEntity token : tokens.findByAuthorizationPkAndStatus(
                authorizationPk, OAuthStatuses.TOKEN_ACTIVE)) {
            if (!OAuthStatuses.TOKEN_TYPE_ACCESS.equals(token.getTokenType())) {
                continue;
            }
            // 已到期的行不可能是「仍可用」，跳过可以省掉一次查库（判据不变，见上面注释）
            if (token.getExpiresAt() != null && !token.getExpiresAt().isAfter(now)) {
                continue;
            }
            if (isAccessTokenUsable(token.getTokenHash())) {
                usable++;
            }
        }
        return usable;
    }

    private OAuthDtos.AdminClientView adminViewOf(OAuthClientEntity client) {
        String clientPk = client.getClientPk();
        return new OAuthDtos.AdminClientView(
                client.getClientId(),
                displayClientName(client),
                client.getRegisteredBy(),
                client.getStatus(),
                authorizations.countByClientPk(clientPk),
                authorizations.countByClientPkAndStatus(clientPk, OAuthStatuses.AUTHORIZATION_ACTIVE),
                tokens.countByClientPkAndStatus(clientPk, OAuthStatuses.TOKEN_ACTIVE),
                client.getCreatedAt(),
                client.getUpdatedAt());
    }

    private Map<String, OAuthClientEntity> loadClients(List<String> clientPks) {
        Map<String, OAuthClientEntity> map = new LinkedHashMap<>();
        if (clientPks.isEmpty()) {
            return map;
        }
        for (OAuthClientEntity client : clients.findAllById(clientPks)) {
            map.put(client.getClientPk(), client);
        }
        return map;
    }

    private OAuthClientEntity requireClient(String clientId) {
        if (!hasText(clientId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "clientId 不能为空");
        }
        return clients.findByClientId(clientId.trim())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "OAuth 客户端不存在：" + clientId.trim()));
    }

    /**
     * 协议侧授权 id → 本表 {@code authorization_pk}（去掉 UUID 的横杠，36 → 32 位）。
     *
     * 详见类注释「本表的授权主键为什么是协议侧授权 id 去横杠」。格式不对时**直接抛**：
     * 静默截断 / 哈希会让两条不同的授权悄悄写到同一主键上，那比签发失败难查得多。
     */
    static String authorizationPkOf(String protocolAuthorizationId) {
        if (protocolAuthorizationId == null || protocolAuthorizationId.isBlank()) {
            throw new IllegalStateException("协议侧授权 id 为空，无法与 T_OAUTH_AUTHORIZATION 对应");
        }
        String compact = protocolAuthorizationId.replace("-", "");
        if (compact.length() != 32) {
            throw new IllegalStateException("协议侧授权 id 不是标准 UUID（" + protocolAuthorizationId + "）："
                    + "去横杠后应正好 32 字符（T_OAUTH_AUTHORIZATION.authorization_pk 是 varchar(32)）。"
                    + "这隐含「Spring Authorization Server 的授权 id 是随机 UUID」的假设，升级该依赖后必须复核");
        }
        return compact;
    }

    private String principalNameOf(OAuth2TokenContext context, OAuth2Authorization protocolAuthorization) {
        Authentication principal = context.getPrincipal();
        String principalName = principal != null ? principal.getName() : protocolAuthorization.getPrincipalName();
        if (!hasText(principalName)) {
            throw new IllegalStateException("令牌上下文里没有授权主体（Principal），无法确定这条授权属于谁");
        }
        return principalName;
    }

    private UserEntity requireUser(String loginName) {
        return users.findByLoginName(loginName).orElseThrow(() -> new IllegalStateException(
                "授权主体对应的账号已不存在：" + loginName
                        + "（签出一枚没有身份的令牌比签发失败更难查，所以这里直接失败）"));
    }

    private static String tokenTypeOf(OAuth2TokenType tokenType) {
        if (OAuth2TokenType.ACCESS_TOKEN.equals(tokenType)) {
            return OAuthStatuses.TOKEN_TYPE_ACCESS;
        }
        if (OAuth2TokenType.REFRESH_TOKEN.equals(tokenType)) {
            return OAuthStatuses.TOKEN_TYPE_REFRESH;
        }
        return null;
    }

    private static OAuth2AuthenticationException invalidGrant(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error("invalid_grant", description, null));
    }

    private static String joinScopes(java.util.Set<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return null;
        }
        List<String> values = scopes.stream().filter(OAuthAuthorizationService::hasText).toList();
        return values.isEmpty() ? null : String.join(" ", values);
    }

    private static List<String> splitScopes(String scopes) {
        if (!hasText(scopes)) {
            return List.of();
        }
        return java.util.Arrays.stream(scopes.trim().split("\\s+"))
                .filter(OAuthAuthorizationService::hasText)
                .toList();
    }

    /** 客户端显示名：{@code client_name} 为空时退回 {@code client_id}（与 {@code OAuthPersistenceConfig} 同口径）。 */
    private static String displayClientName(OAuthClientEntity client) {
        if (client == null) {
            return null;
        }
        String name = client.getClientName();
        return hasText(name) ? name : client.getClientId();
    }

    private static LocalDateTime toLocalDateTime(Instant instant, LocalDateTime fallback) {
        return instant == null ? fallback : LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static String clientIpOf(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (hasText(forwarded)) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }

    private static String userAgentOf(HttpServletRequest request) {
        return request == null ? null : request.getHeader("User-Agent");
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    /** 主键生成：varchar(32)，UUID 去横杠（与 {@code OAuthPersistenceConfig#newId} / {@code UserService#newId} 同形态）。 */
    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
