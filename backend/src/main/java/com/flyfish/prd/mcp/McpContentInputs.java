package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.List;

/**
 * MCP **内容创作域**写工具的专用入参形状（配套 {@link McpContentTools}）。
 *
 * ## 为什么每个工具单独一份 record
 *
 * 与 {@link McpToolInputs} 同一个原因：Spring AI 2.0.1 生成工具入参 schema 时，
 * 字段的 `required` 先看 {@link McpToolParam#required()}，**annotation 不在就回落成"必填"**。
 * 直接拿业务 DTO 当入参会把大量"可选 / 缺省 = 不改"的字段标成必填，误导 AI 客户端。
 * 所以这里逐项写 {@code @McpToolParam(description = …, required = …)}：
 * 标 true 的与接口契约的必填项一一对应，其余一律 false。
 *
 * ## 三条保持不变的约束
 *
 * - **可选数值用包装类型**（如 {@code chapterNo} 是 {@code Integer}）：`int` 会把"没传"变成 `0`；
 * - **"null = 不改"与"空串 = 清空"是两件事**：这里原样保留，不把空串折成 null、也不补默认值；
 * - **不含身份与状态**：没有 `creatorId` / `userId` / `status`——归属来自 {@code CurrentUser}，
 *   状态只由既有 Service 的状态机决定。
 *
 * 这些 record 只负责「形状 + 必填标注」，**不含任何业务规则**；真正的映射在
 * {@link McpContentTools} 里，逐项交给既有 Service 判定。
 */
public final class McpContentInputs {

    private McpContentInputs() {
    }

    // ---------- 剧本 ----------

    /**
     * `update_scenario` 的入参：**部分更新**。
     *
     * `scenarioName` / `scenarioSummary` / `coverUrl` 均为"null / 不传 = 不改"；
     * `coverUrl` 传空串是**有意义的业务值**：清掉自定义封面、回到默认封面（契约 §2.2）。
     */
    public record UpdateScenarioInput(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "新剧本名称（可选）；null / 不传 = 不改；空白名称会被服务层忽略（不改）",
                    required = false) String scenarioName,
            @McpToolParam(description = "新剧本简介（可选）；null / 不传 = 不改；传空串 = 清空简介",
                    required = false) String scenarioSummary,
            @McpToolParam(description = "新封面图地址（可选）；null / 不传 = 不改；"
                    + "传空串 = 清空自定义封面、回到默认封面", required = false) String coverUrl) {
    }

    /**
     * `save_scenario_forbidden` 的入参：三份清单的**最终内容**，整体替换语义。
     *
     * 三列都标 `required = true`：清空某一列必须**显式传空数组** `[]`，
     * 防的是 AI 漏传一个字段就把既有清单清空（服务层对 null 与空数组同按清空处理，所以 schema 层先卡一道；
     * 客户端若硬传 `null`，服务层仍按清空处理）。
     */
    public record SaveScenarioForbiddenInput(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "禁用天赋ID列表（必填，整体替换的最终内容；传 [] = 清空天赋清单；"
                    + "每个 id 不能为空、不能重复）", required = true) List<String> talentIds,
            @McpToolParam(description = "禁用技能ID列表（必填，整体替换的最终内容；传 [] = 清空技能清单；"
                    + "每个 id 不能为空、不能重复）", required = true) List<String> skillIds,
            @McpToolParam(description = "禁用物品ID列表（必填，整体替换的最终内容；传 [] = 清空物品清单；"
                    + "每个 id 不能为空、不能重复）", required = true) List<String> itemIds) {
    }

    // ---------- 独立章节 / 章节 ----------

    /** `create_standalone_chapter` 的入参：只有章节名必填；独立章节没有剧本、没有序号。 */
    public record CreateStandaloneChapterInput(
            @McpToolParam(description = "章节名称（必填，最长 200 字）", required = true) String chapterName,
            @McpToolParam(description = "章节正文（可选，最长 20000 字）", required = false)
            String chapterContent) {
    }

    /**
     * `update_chapter` 的入参：**部分更新**。
     *
     * `chapterName` / `chapterContent` 为 null / 不传 = 不改；`chapterContent` 传空串 = 清空正文。
     */
    public record UpdateChapterInput(
            @McpToolParam(description = "章节ID（必填，必须对该章节有写权限：独立章节看创建者，"
                    + "已挂载章节看所属剧本创建者）", required = true) String chapterId,
            @McpToolParam(description = "新章节名称（可选）；null / 不传 = 不改；空白名称会被服务层忽略（不改）",
                    required = false) String chapterName,
            @McpToolParam(description = "新章节正文（可选）；null / 不传 = 不改；传空串 = 清空正文（最长 20000 字）",
                    required = false) String chapterContent) {
    }

    /**
     * `attach_chapter` 的入参：把独立章节挂到剧本上时，序号才有意义。
     *
     * `chapterNo` 是包装类型 `Integer`：缺省是"没填"，不是"第 0 章"。
     * 服务层入参是原始类型 `int`，所以由 {@link McpContentTools} 显式拦一条必填提示。
     */
    public record AttachChapterInput(
            @McpToolParam(description = "要挂载的独立章节ID（必填，必须是当前身份的独立章节，"
                    + "且尚未被任何剧本使用）", required = true) String chapterId,
            @McpToolParam(description = "目标剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "章节序号（必填，整数 ≥ 1，在同一剧本内唯一）", required = true)
            Integer chapterNo) {
    }

    // ---------- 世界观 ----------

    /** `create_worldview` 的入参：只有标题必填；新世界观固定以启用起步（状态不在入参里）。 */
    public record CreateWorldviewInput(
            @McpToolParam(description = "世界观标题（必填，去首尾空白后非空，最长 200 字）", required = true)
            String worldviewTitle,
            @McpToolParam(description = "世界观正文（可选，最长 20000 字）", required = false)
            String worldviewContent,
            @McpToolParam(description = "封面图地址（可选）；不传 / 空 = 用默认封面", required = false)
            String coverUrl) {
    }

    /**
     * `update_worldview` 的入参：**部分更新**。
     *
     * 三个字段均为"null / 不传 = 不改"；`worldviewContent` 传空串 = 清空正文；
     * `coverUrl` 传空串 = 清掉自定义封面、回到默认封面；
     * `worldviewTitle` 不能传空白（服务层 `requireTitle` 会报 40000）。
     */
    public record UpdateWorldviewInput(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId,
            @McpToolParam(description = "新标题（可选）；null / 不传 = 不改；"
                    + "传空白标题会报 40000（标题不能为空）", required = false) String worldviewTitle,
            @McpToolParam(description = "新正文（可选）；null / 不传 = 不改；传空串 = 清空正文（最长 20000 字）",
                    required = false) String worldviewContent,
            @McpToolParam(description = "新封面图地址（可选）；null / 不传 = 不改；"
                    + "传空串 = 清空自定义封面、回到默认封面", required = false) String coverUrl) {
    }
}
