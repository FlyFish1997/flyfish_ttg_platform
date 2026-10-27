package com.flyfish.prd.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 批次 46 / 质量收尾：{@link AiAutoRotationProperties} 的**越界启动失败**判据
 * （批次 45 / D71，契约 §51.3：`tick-ms` 范围 500..60000，越界启动失败）。
 *
 * 批次 45 的独立验证把这条写成「只有手工 probe」——因为越界会让整个 Spring 上下文起不来，
 * 没法放进 `@SpringBootTest`。本类不启 Spring，直接 new 一个配置对象再调 {@code validate()}，
 * 把「边界合法 / 越界抛错 / 报错文案带范围与当前值」三条判据钉住。
 */
class AiAutoRotationPropertiesTest {

    @Test
    void defaultsAreEnabledAndThreeSeconds() {
        AiAutoRotationProperties properties = new AiAutoRotationProperties();
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.getTickMs()).isEqualTo(3000L);
        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void boundaryValuesAreAccepted() {
        for (long tick : new long[]{500L, 3000L, 60000L}) {
            AiAutoRotationProperties properties = new AiAutoRotationProperties();
            properties.setTickMs(tick);
            assertThatCode(properties::validate)
                    .as("tick-ms=%s 应在 500..60000 内被接受", tick)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void belowLowerBoundFailsStartup() {
        AiAutoRotationProperties properties = new AiAutoRotationProperties();
        properties.setTickMs(499L);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500..60000")
                .hasMessageContaining("499");
    }

    @Test
    void aboveUpperBoundFailsStartup() {
        AiAutoRotationProperties properties = new AiAutoRotationProperties();
        properties.setTickMs(60001L);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500..60000")
                .hasMessageContaining("60001");
    }
}
