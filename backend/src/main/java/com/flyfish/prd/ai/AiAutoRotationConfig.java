package com.flyfish.prd.ai;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 打开 Spring 的定时任务支持（批次 45 / D71，契约 §51.3）。全项目**只有这一处**
 * {@code @EnableScheduling}——调度器只有自动轮转这一个（§51.9 明确不做重试队列 / 超时定时器）。
 *
 * 「单线程」是 {@code @EnableScheduling} 的默认行为：不注册 {@code TaskScheduler} 时 Spring Boot
 * 用一个单线程的 {@code ThreadPoolTaskScheduler}，所以 {@code fixedDelay} 天然不会重入
 * （契约 §51.2 第 4 条「上一轮未结束不会重入」）。本批**刻意不配置线程池**：多线程会让
 * 「同一战役同一 tick 至多一条」失去保证。
 *
 * 放在 {@code ai} 包（而不是 {@code config} 包）是因为它是自动轮转的一部分：
 * 批次 45 的写范围就是 {@code ai} / {@code operationlog} 两个包。
 */
@Configuration
@EnableScheduling
public class AiAutoRotationConfig {
}
