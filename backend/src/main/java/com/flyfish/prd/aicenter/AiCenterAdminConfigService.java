package com.flyfish.prd.aicenter;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;

/**
 * 平台级 AI 中心连接的读写与对外视图（全平台固定单行，主键 {@link #PLATFORM_ID}）。
 * 任一管理员读写同一行；所有管理员与店家的同步共用这套配置。Token 只在这里加密 / 解密，视图永远不含它。
 */
@Service
public class AiCenterAdminConfigService {

    /** 表 T_AI_CENTER_ADMIN_CONFIG 的唯一平台行主键（沿用原表名 / 结构，不再按管理员隔离）。 */
    public static final String PLATFORM_ID = "PLATFORM";

    private final AiCenterAdminConfigRepository repository;
    private final AiCenterTokenCrypto tokenCrypto;

    public AiCenterAdminConfigService(AiCenterAdminConfigRepository repository,
                                      AiCenterTokenCrypto tokenCrypto) {
        this.repository = repository;
        this.tokenCrypto = tokenCrypto;
    }

    @Transactional(readOnly = true)
    public AiCenterAdminConfigDtos.AiCenterConfigView get() {
        return viewOf(repository.findById(PLATFORM_ID).orElse(null));
    }

    /**
     * 保存配置。{@code baseUrl} 校验为 http/https 根地址并去掉末尾斜杠；Token 为空保留旧密文。
     */
    @Transactional
    public AiCenterAdminConfigDtos.AiCenterConfigView update(
            AiCenterAdminConfigDtos.UpdateAiCenterConfigRequest request) {
        AiCenterAdminConfigDtos.UpdateAiCenterConfigRequest req = request == null
                ? new AiCenterAdminConfigDtos.UpdateAiCenterConfigRequest(null, null, null) : request;
        AiCenterAdminConfigEntity entity = repository.findById(PLATFORM_ID)
                .orElseGet(() -> new AiCenterAdminConfigEntity(PLATFORM_ID));
        LocalDateTime now = LocalDateTime.now();
        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(now);
        }
        entity.setBaseUrl(normalizeBaseUrl(req.baseUrl()));
        entity.setAiCenterUserId(normalizeAiCenterUserId(req.aiCenterUserId()));
        String rawToken = req.authToken();
        if (rawToken != null && !rawToken.trim().isEmpty()) {
            String token = rawToken.trim();
            if (token.length() > 2048) {
                throw new BizException(ErrorCode.PARAM_INVALID, "authToken 最长 2048 字符");
            }
            try {
                entity.setAuthTokenCipher(tokenCrypto.encrypt(PLATFORM_ID, token));
            } catch (RuntimeException e) {
                throw new BizException(ErrorCode.INTERNAL, "AI 中心鉴权 Token 加密失败，请检查服务端加密配置");
            }
        }
        // rawToken 为 null / 空 / 全空白：保留旧密文；首次配置则仍为空 → configured=false
        entity.setUpdatedAt(now);
        return viewOf(repository.save(entity));
    }

    /**
     * 同步前置：平台行三项齐全才返回解密后的配置；否则抛 40000（可读提示，不含任何 Token 信息）。
     */
    @Transactional(readOnly = true)
    public ResolvedConfig requireConfigured() {
        AiCenterAdminConfigEntity entity = repository.findById(PLATFORM_ID).orElse(null);
        if (entity == null || isBlank(entity.getBaseUrl()) || isBlank(entity.getAiCenterUserId())
                || isBlank(entity.getAuthTokenCipher())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "平台尚未配置 AI 中心连接：请先由任一管理员在「运营管理 → AI中心配置」填写 AI 中心地址、用户 ID 与鉴权 Token");
        }
        String token;
        try {
            token = tokenCrypto.decrypt(PLATFORM_ID, entity.getAuthTokenCipher());
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "平台 AI 中心配置中的鉴权 Token 无法解密（服务端加密密钥可能已更换），请管理员重新保存 Token");
        }
        return new ResolvedConfig(entity.getBaseUrl(), entity.getAiCenterUserId(), token);
    }

    private static AiCenterAdminConfigDtos.AiCenterConfigView viewOf(AiCenterAdminConfigEntity entity) {
        if (entity == null) {
            return new AiCenterAdminConfigDtos.AiCenterConfigView("", "", false, false);
        }
        boolean hasToken = !isBlank(entity.getAuthTokenCipher());
        boolean configured = !isBlank(entity.getBaseUrl()) && !isBlank(entity.getAiCenterUserId()) && hasToken;
        return new AiCenterAdminConfigDtos.AiCenterConfigView(
                entity.getBaseUrl() == null ? "" : entity.getBaseUrl(),
                entity.getAiCenterUserId() == null ? "" : entity.getAiCenterUserId(),
                hasToken, configured);
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > 500) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 中心地址最长 500 字符");
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 中心地址不是合法 URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "AI 中心地址必须是 http:// 或 https:// 开头的根地址，不能带账号信息、查询串或片段");
        }
        return value.replaceAll("/+$", "");
    }

    private static String normalizeAiCenterUserId(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > 128) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 中心用户 ID 最长 128 字符");
        }
        if (value.contains("/")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 中心用户 ID 不能包含斜杠 /");
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** 仅服务层内部使用：解密后的同步配置，不得直接序列化到任何响应。 */
    public record ResolvedConfig(String baseUrl, String aiCenterUserId, String authToken) {
    }
}
