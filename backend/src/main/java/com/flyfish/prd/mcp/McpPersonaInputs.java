package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * MCP 人格域写工具的入参形状（配套 {@link McpPersonaTools}）。
 * 不含 creatorId / status：归属来自当前令牌，状态由服务层决定。
 */
public final class McpPersonaInputs {

    private McpPersonaInputs() {
    }

    /** create_persona：新建人格固定启用，只有名称必填。 */
    public record CreatePersonaInput(
            @McpToolParam(description = "人格名称（必填，去首尾空白后非空，最长 200 字符）", required = true)
            String personaName,
            @McpToolParam(description = "所属 PRD 世界观ID（必填；必须存在且当前身份可见，可先 list_my_worldviews / list_shared_worldviews 获取）",
                    required = true) String worldviewId,
            @McpToolParam(description = "身份 / 定位（可选，最长 200 字符）", required = false) String title,
            @McpToolParam(description = "人格简介（可选，最长 4000 字符）", required = false) String description,
            @McpToolParam(description = "系统提示词（可选，最长 20000 字符）", required = false) String systemPrompt,
            @McpToolParam(description = "标签（可选，英文或中文逗号分隔，最长 1000 字符；自动去重并用英文逗号连接）",
                    required = false) String tags) {
    }

    /**
     * update_persona：部分更新。
     * 全部字段 null / 不传 = 不改；title / description / systemPrompt / tags 传空串 = 清空；
     * personaName 传空白会报 40000（名称不能为空）；worldviewId 非 null 时必须非空白且当前身份可见（不可清空）。
     */
    public record UpdatePersonaInput(
            @McpToolParam(description = "人格ID（必填，必须是当前身份创建的）", required = true)
            String personaId,
            @McpToolParam(description = "新人格名称（可选）；null / 不传 = 不改；空白名称会报 40000", required = false)
            String personaName,
            @McpToolParam(description = "新的所属 PRD 世界观ID（可选）；null / 不传 = 不改；"
                    + "传空白会报 40000；必须存在且当前身份可见", required = false) String worldviewId,
            @McpToolParam(description = "新身份 / 定位（可选）；null / 不传 = 不改；传空串 = 清空",
                    required = false) String title,
            @McpToolParam(description = "新人格简介（可选）；null / 不传 = 不改；传空串 = 清空",
                    required = false) String description,
            @McpToolParam(description = "新系统提示词（可选）；null / 不传 = 不改；传空串 = 清空",
                    required = false) String systemPrompt,
            @McpToolParam(description = "新标签（可选）；null / 不传 = 不改；传空串 = 清空",
                    required = false) String tags) {
    }
}
