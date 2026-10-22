package com.flyfish.prd.scenario;

import java.time.LocalDateTime;

/**
 * 内容的传输对象。
 *
 * 两个刻意的设计：
 * 1. **入参里没有 `creatorId` / `status`**——创建人和状态由服务端决定，绝不让调用方声明；
 * 2. **列表与详情分开两个 record**：列表**不带正文**（一章 20000 字，一列十几章就是几十万字节，
 *    列表接口带上它纯属自伤），详情才带。
 */
public final class ScenarioDtos {

    private ScenarioDtos() {
    }

    // ---------- 剧本 ----------

    public record CreateScenarioRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String scenarioName,

            @jakarta.validation.constraints.Size(max = 1000) String scenarioSummary,

            /**
             * 可选：创建即挂载的世界观（批次 35 / D31，契约 §42.3「既有端点扩展」）。
             * 规则同 §42.4.2：存在（40425）→ 启用（40939）→ 创建者或有效授权（40306）。
             */
            String worldviewId) {
    }

    public record UpdateScenarioRequest(
            @jakarta.validation.constraints.Size(max = 200) String scenarioName,
            @jakarta.validation.constraints.Size(max = 1000) String scenarioSummary) {
    }

    public record ScenarioView(
            String scenarioId,
            String scenarioName,
            String scenarioSummary,
            /** 挂载的世界观；未挂为 null（批次 35 / D31，只增既有字段）。 */
            String worldviewId,
            String creatorId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static ScenarioView of(ScenarioEntity entity) {
            return new ScenarioView(
                    entity.getScenarioId(), entity.getScenarioName(), entity.getScenarioSummary(),
                    entity.getWorldviewId(),
                    entity.getCreatorId(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 转让请求（Q-51 / Q-54）。
     *
     * `toUserId` 是**接收方的用户ID**，必须是店家账号；转让**即刻生效**，不需要对方接受。
     * 只有已发布的内容能转让。
     */
    public record TransferRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    // ---------- 章节 ----------

    public record CreateChapterRequest(
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Min(1) Integer chapterNo,

            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String chapterName,

            @jakarta.validation.constraints.Size(max = ChapterEntity.MAX_CONTENT_LENGTH) String chapterContent) {
    }

    public record UpdateChapterRequest(
            @jakarta.validation.constraints.Size(max = 200) String chapterName,

            @jakarta.validation.constraints.Size(max = ChapterEntity.MAX_CONTENT_LENGTH) String chapterContent) {
    }

    /**
     * 建**独立章节**（Q-55）：先于剧本存在，所以**没有 `chapterNo`、也没有剧本**。
     * 序号要等它被挂到某个剧本上时才有意义（见 {@link AttachChapterRequest}）。
     */
    public record CreateStandaloneChapterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String chapterName,

            @jakarta.validation.constraints.Size(max = ChapterEntity.MAX_CONTENT_LENGTH) String chapterContent) {
    }

    /** 把独立章节挂到某个剧本上：这时才需要序号（在同一剧本内唯一）。 */
    public record AttachChapterRequest(
            @jakarta.validation.constraints.NotBlank String scenarioId,

            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Min(1) Integer chapterNo) {
    }

    /** 列表用：**不含正文**，只给长度，够列表页显示"约 N 字"。 */
    public record ChapterSummary(
            String chapterId,
            String scenarioId,
            Integer chapterNo,
            String chapterName,
            String status,
            int contentLength,
            LocalDateTime updatedAt) {

        public static ChapterSummary of(ChapterEntity entity) {
            String content = entity.getChapterContent();
            return new ChapterSummary(
                    entity.getChapterId(), entity.getScenarioId(), entity.getChapterNo(),
                    entity.getChapterName(), entity.getStatus(),
                    content == null ? 0 : content.length(),
                    entity.getUpdatedAt());
        }
    }

    public record ChapterView(
            String chapterId,
            String scenarioId,
            Integer chapterNo,
            String chapterName,
            String chapterContent,
            String creatorId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static ChapterView of(ChapterEntity entity) {
            return new ChapterView(
                    entity.getChapterId(), entity.getScenarioId(), entity.getChapterNo(),
                    entity.getChapterName(), entity.getChapterContent(), entity.getCreatorId(),
                    entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }
}
