package com.flyfish.prd.scenario;

import com.flyfish.prd.asset.DefaultAssets;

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
            String worldviewId,

            /**
             * 可选：封面地址（批次 63，契约 §2.2）。`null` / 空白 = 用默认封面。
             * 列宽 500，与 `T_SCENARIO.cover_url` 一致。
             *
             * 顺序排在 `worldviewId` **之后**：本批是「只增既有字段」的扩展，
             * 新字段追加在末尾，既有按位置传参的调用点一处都不用改。
             */
            @jakarta.validation.constraints.Size(max = 500) String coverUrl) {
    }

    public record UpdateScenarioRequest(
            @jakarta.validation.constraints.Size(max = 200) String scenarioName,
            @jakarta.validation.constraints.Size(max = 1000) String scenarioSummary,

            /**
             * 可选：封面地址（批次 63，契约 §2.2）。**`null` = 不改**（与改卡「只改非空项」同口径）；
             * 传空串 = 「清掉自定义封面、回到默认图」——它是另一个业务动作，所以这里不把空串折成 null。
             */
            @jakarta.validation.constraints.Size(max = 500) String coverUrl) {
    }

    /**
     * 剧本视图。**列表页与详情页共用这一份**，所以封面两项两边都有。
     *
     * 批次 63（契约 §2.2）：在 `scenarioSummary` **之后**插入两项——
     * `coverUrl`（**生效值**，永不为 `null`）与 `coverIsDefault`（`true` = 没有自定义封面）。
     * 位置是契约钉死的，测试按顺序断言。
     */
    public record ScenarioView(
            String scenarioId,
            String scenarioName,
            String scenarioSummary,
            /** 封面**生效值**：自定义封面，或者服务端补上的默认封面地址（永不为 `null`）。 */
            String coverUrl,
            /** `true` = 这个剧本**没有**自定义封面，`coverUrl` 是默认图（契约 §2.2）。 */
            boolean coverIsDefault,
            /** 挂载的世界观；未挂为 null（批次 35 / D31，只增既有字段）。 */
            String worldviewId,
            String creatorId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static ScenarioView of(ScenarioEntity entity) {
            // 默认封面的补全是**读侧**行为（与契约 §4.3 同一条道理）：列里只存用户填的值，
            // 生效值在这里由唯一实现 DefaultAssets 换算——不写库、也不把默认值塞回实体。
            String customCoverUrl = entity.getCoverUrl();
            return new ScenarioView(
                    entity.getScenarioId(), entity.getScenarioName(), entity.getScenarioSummary(),
                    DefaultAssets.scenarioCoverUrl(customCoverUrl),
                    DefaultAssets.isDefaultScenarioCover(customCoverUrl),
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
