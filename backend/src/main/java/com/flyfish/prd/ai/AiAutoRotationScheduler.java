package com.flyfish.prd.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 自动轮转的**定时触发器**（批次 45 / D71，契约 §51.3）。真正的规则在
 * {@link AiAutoRotationService}；本类只做四件事：
 *
 * 1. 按配置项 {@code app.ai-center.auto-rotation.tick-ms} 定时跑（{@code fixedDelay}：
 *    上一轮跑完再等一个间隔，**不重入**——契约 §51.2 第 4 条）；
 * 2. 前置检查：`app.ai-center.enabled = true` 且 `base-url` 非空，否则**空转不报错**（§51.3）；
 * 3. 取扫描对象：`ai_enabled = 1` **且** `auto_rotation_enabled = 1` 的战役（§51.2）；
 * 4. 串行处理，**单个战役失败不影响其它战役**：每个战役一个 try/catch，异常只记 warn。
 *
 * 单线程由 {@link AiAutoRotationConfig} 的 {@code @EnableScheduling} 默认调度器保证
 * （不注册自定义 {@code TaskScheduler}）。
 */
@Component
public class AiAutoRotationScheduler {

    private static final Logger log = LoggerFactory.getLogger(AiAutoRotationScheduler.class);

    private final AiAutoRotationProperties properties;
    private final AiCenterClient aiCenterClient;
    private final AiCampaignConfigRepository configRepository;
    private final AiAutoRotationService rotationService;

    public AiAutoRotationScheduler(AiAutoRotationProperties properties,
                                   AiCenterClient aiCenterClient,
                                   AiCampaignConfigRepository configRepository,
                                   AiAutoRotationService rotationService) {
        this.properties = properties;
        this.aiCenterClient = aiCenterClient;
        this.configRepository = configRepository;
        this.rotationService = rotationService;
    }

    /**
     * 一轮扫描。{@code fixedDelayString} 的默认值与 {@link AiAutoRotationProperties} 一致（3000）：
     * 这里由 Spring 自己解析占位符，不走属性类的 {@code @PostConstruct} 校验。
     */
    @Scheduled(fixedDelayString = "${app.ai-center.auto-rotation.tick-ms:3000}")
    public void tick() {
        if (!properties.isEnabled() || !aiCenterClient.isConfigured()) {
            return; // 调度器关掉 / AI 中心未配置：空转，不报错（契约 §51.3）
        }
        List<AiCampaignConfigEntity> configs =
                configRepository.findByAiEnabledAndAutoRotationEnabledOrderByCampaignIdAsc(1, 1);
        for (AiCampaignConfigEntity config : configs) {
            String campaignId = config.getCampaignId();
            try {
                rotationService.rotate(campaignId);
            } catch (RuntimeException e) {
                // 单个战役失败不影响其它战役（契约 §51.3）；事务已在该战役的 rotate() 内回滚。
                log.warn("自动轮转处理战役 {} 失败，跳过该战役继续下一轮：{}", campaignId, e.getMessage(), e);
            }
        }
    }
}
