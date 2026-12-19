package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * MCP **建筑域改 / 管类工具**的专用入参形状（契约见 `docs/MCP适配层.md`）。
 *
 * ## 为什么不直接复用业务 DTO
 *
 * 与 {@link McpToolInputs} 同一条原因：Spring AI 生成工具入参 schema 时，
 * 字段的 `required` 先问 {@link McpToolParam#required()}，注解不在就回落成「必填」。
 * 直接拿 {@code BuildingDtos.UpdateBuildingRequest} 当入参会把可选的
 * `buildingName` / `buildingDesc` / `destructible` 全部标成必填，
 * 而它们恰恰是「不传 = 不改这一项」。
 *
 * ## 保持不变的约束
 *
 * - **「没传」的数值用包装类型 `Integer`，不用 `int`**：`destructible` 的 `0` 是合法值
 *   （不可摧毁），用 `int` 会把「没传」变成 `0`，静默把建筑改成不可摧毁。
 * - **名称 / 说明 / 可摧毁的 `null` 原样交给 Service**：`null` = 不改这一项，
 *   这里不塞默认值、不预判空串（空名 = 不改名由 Service 定）。
 * - **不含身份、归属与状态**：没有 `ownerId` / `fromUserId` / `status`，
 *   也没有形状 `cells`（形状不可改，入参里根本不存在这一项）。
 * - **只负责「形状 + 必填标注」**，不含任何业务规则；映射在 {@link McpBuildingTools}。
 */
public final class McpBuildingInputs {

    private McpBuildingInputs() {
    }

    /**
     * `update_building` 的入参：要改哪栋楼必填，名称 / 说明 / 可摧毁三项都可选。
     *
     * 形状不可改：{@code BuildingDtos.UpdateBuildingRequest} 里没有 `cells`，
     * 这里也一样没有——不是「收下再忽略」，而是调用方根本无从传入。
     */
    public record UpdateBuildingInput(
            @McpToolParam(description = "要修改的建筑ID（必填，必须是当前身份所有的建筑）",
                    required = true) String buildingId,
            @McpToolParam(description = "建筑名称（可选，最长 200 字符；不传或空白 = 不改名称）",
                    required = false) String buildingName,
            @McpToolParam(description = "建筑说明（可选，最长 2000 字符；不传 = 不改说明）",
                    required = false) String buildingDesc,
            @McpToolParam(description = "是否可摧毁：0 = 不可摧毁 / 1 = 可摧毁（可选；不传 = 不改）",
                    required = false) Integer destructible) {
    }
}
