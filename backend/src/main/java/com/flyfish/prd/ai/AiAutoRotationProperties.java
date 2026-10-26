package com.flyfish.prd.ai;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 自动轮转调度器的配置项（批次 45 / D71，契约 §51.3）。**不进库**——它控制的是「调度器本身」；
 * 每个战役是否轮转看 {@code T_AI_CAMPAIGN_CONFIG.auto_rotation_enabled}（缺省 0 = 关）。
 *
 * 两个配置项：
 * <ul>
 *   <li>{@code app.ai-center.auto-rotation.enabled}：默认 {@code true}（调度器总开关）；</li>
 *   <li>{@code app.ai-center.auto-rotation.tick-ms}：默认 {@code 3000}，范围 <b>500..60000</b>，
 *       **越界启动失败</b>（本项目口径：配置错了必须在启动时炸，而不是静默空转）。</li>
 * </ul>
 *
 * 「越界启动失败」为什么放在 {@link PostConstruct} 而不是校验注解：注解校验需要
 * {@code @Validated} + 校验器的组合，报错信息落在绑定阶段、看不出是哪个业务项；这里一条
 * 显式判断就能把「允许范围」和「当前值」一起写进启动失败信息，与配置项注释逐字对应。
 *
 * 为什么还要在 {@code @Scheduled} 里再写一遍占位符默认值：{@code @Scheduled} 的
 * {@code fixedDelayString} 由 Spring 自己解析，不经过本类——两处默认值不一致会导致
 * 「不配 yml 时按 3000 跑、配了但写成空值时又是另一套」，所以默认值在两处都写死同一个数
 * （{@code application.yml} 里同样给 {@code 3000}）。
 */
@Component
@ConfigurationProperties(prefix = "app.ai-center.auto-rotation")
public class AiAutoRotationProperties {

    /** 调度器总开关（默认开；关掉后仍保留 bean，只是不扫描——契约 §51.3「空转」口径）。 */
    private boolean enabled = true;

    /** 每轮间隔（毫秒），默认 3000；范围 500..60000。 */
    private long tickMs = 3000L;

    @PostConstruct
    void validate() {
        if (tickMs < AiCodes.MIN_AUTO_ROTATION_TICK_MS || tickMs > AiCodes.MAX_AUTO_ROTATION_TICK_MS) {
            throw new IllegalStateException(
                    "app.ai-center.auto-rotation.tick-ms 必须在 "
                            + AiCodes.MIN_AUTO_ROTATION_TICK_MS + ".."
                            + AiCodes.MAX_AUTO_ROTATION_TICK_MS + " 之间（当前 " + tickMs + "）");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getTickMs() {
        return tickMs;
    }

    public void setTickMs(long tickMs) {
        this.tickMs = tickMs;
    }
}
