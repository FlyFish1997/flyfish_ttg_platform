package com.flyfish.prd.aicenter;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.worldview.WorldviewEntity;
import com.flyfish.prd.worldview.WorldviewService;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把 PRD 世界观同步到平台级 AI 中心连接（任一管理员配置的单行，全平台共用）。
 *
 * <p>权限：创建者本人（店家 / 管理员）或 ADMIN（可同步任意世界观）；其它店家 40302。
 * 维度：{@code <平台配置的 aicenter 用户ID>/<创建者段>}。创建者是管理员账号时第二段也是配置的
 * aicenter 用户ID（{@code adminId/adminId}）；否则第二段是世界观的 PRD creatorId（店家用户ID）。
 * 已保存过 aicenter worldviewId 时请求带旧 id（更新），否则为 null（新建）。
 * 只有收到成功响应并解析出新的 worldviewId 才回写；任何失败都不改已保存 id。
 */
@Service
public class AiCenterWorldviewSyncService {

    private final AiCenterAdminConfigService configService;
    private final AiCenterSyncClient syncClient;
    private final WorldviewService worldviewService;
    private final UserRepository userRepository;

    public AiCenterWorldviewSyncService(AiCenterAdminConfigService configService,
                                        AiCenterSyncClient syncClient,
                                        WorldviewService worldviewService,
                                        UserRepository userRepository) {
        this.configService = configService;
        this.syncClient = syncClient;
        this.worldviewService = worldviewService;
        this.userRepository = userRepository;
    }

    public WorldviewEntity sync(String worldviewId, String operatorId) {
        // 先判世界观存在性（40425）与创建者本人 / 管理员（否则 40302），再判平台配置是否完整（40000）
        WorldviewEntity worldview = worldviewService.requireSyncable(worldviewId, operatorId);
        AiCenterAdminConfigService.ResolvedConfig config = configService.requireConfigured();

        UserEntity creator = worldview.getCreatorId() == null ? null
                : userRepository.findById(worldview.getCreatorId()).orElse(null);
        String secondSegment = creator != null && Roles.ADMIN.equals(creator.getUserType())
                ? config.aiCenterUserId() : worldview.getCreatorId();
        String dimension = config.aiCenterUserId() + "/" + secondSegment;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("worldviewId", worldview.getAiCenterWorldviewId());
        payload.put("externalId", worldview.getWorldviewId());
        payload.put("dimension", dimension);
        payload.put("name", worldview.getWorldviewTitle());
        payload.put("content", worldview.getWorldviewContent() == null ? "" : worldview.getWorldviewContent());

        AiCenterSyncClient.SyncResponse response = syncClient.sync(config.baseUrl(), config.authToken(), payload);
        // 网络调用成功后才会走到这里；失败在上一行抛出，数据库里的旧 id 保持原样
        return worldviewService.saveAiCenterWorldviewId(worldviewId, response.worldviewId());
    }
}
