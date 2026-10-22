package com.flyfish.prd.worldview;

import java.time.LocalDateTime;

/**
 * 世界观模块的传输对象（批次 35 / D31，契约 §42.3）。
 *
 * 与项目其它 DTO 同一条纪律：**入参里没有 `creatorId`、没有 `status`**——创建人由服务端
 * 按当前登录用户填，状态由服务端决定；`worldviewId` 也绝不从请求体收。
 *
 * 视图字段与契约 §42.3 的冻结形状逐字一致（只增不减）：
 * - {@link WorldviewView}：7 字段；
 * - {@link WorldviewShareView}：5 字段（**不含** `fromUserId` / `updatedAt`，这是契约的冻结形状）；
 * - {@link ScenarioWorldviewView}：6 字段，`source ∈ {NONE, LIVE, SNAPSHOT}`。
 */
public final class WorldviewDtos {

    private WorldviewDtos() {
    }

    // ---------- 世界观 ----------

    public record CreateWorldviewRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_TITLE_LENGTH)
            String worldviewTitle,

            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_CONTENT_LENGTH)
            String worldviewContent) {
    }

    /** 部分更新：只改 `title` / `content`，不动 `status` / `creatorId`（§42.4.1）。 */
    public record UpdateWorldviewRequest(
            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_TITLE_LENGTH)
            String worldviewTitle,

            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_CONTENT_LENGTH)
            String worldviewContent) {
    }

    public record WorldviewView(
            String worldviewId,
            String worldviewTitle,
            String worldviewContent,
            String creatorId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static WorldviewView of(WorldviewEntity entity) {
            return new WorldviewView(entity.getWorldviewId(), entity.getWorldviewTitle(),
                    entity.getWorldviewContent(), entity.getCreatorId(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    // ---------- 授权 ----------

    public record ShareRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    public record TransferRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    public record WorldviewShareView(
            String shareId,
            String worldviewId,
            String toUserId,
            String status,
            LocalDateTime createdAt) {

        public static WorldviewShareView of(WorldviewShareEntity entity) {
            return new WorldviewShareView(entity.getShareId(), entity.getWorldviewId(),
                    entity.getToUserId(), entity.getStatus(), entity.getCreatedAt());
        }
    }

    // ---------- 剧本侧：挂载与读取 ----------

    /**
     * `PUT /api/scenarios/{scenarioId}/worldview` 的请求体。
     *
     * `worldviewId = null` 明确表示**解挂**（不是"没传这个字段"），所以这里不能用
     * `@NotBlank`，也不做缺省补全——`null` 就是业务值。
     */
    public record SetScenarioWorldviewRequest(String worldviewId) {
    }

    /**
     * 剧本的世界观视图。
     *
     * - 未挂载 → `source = NONE`，其余字段全 `null`；
     * - **无快照且已挂载 → `source = LIVE`**（实时读 `T_WORLDVIEW`，含已停用 / 已转让的，§42.4.4）；
     * - **快照存在 → `source = SNAPSHOT`**（含已回退草稿的剧本，与剧本状态无关），读首次发布时抄下的快照。
     */
    public record ScenarioWorldviewView(
            String source,
            String worldviewId,
            String worldviewTitle,
            String worldviewContent,
            String creatorId,
            LocalDateTime versionTime) {

        public static final String SOURCE_NONE = "NONE";
        public static final String SOURCE_LIVE = "LIVE";
        public static final String SOURCE_SNAPSHOT = "SNAPSHOT";

        public static ScenarioWorldviewView none() {
            return new ScenarioWorldviewView(SOURCE_NONE, null, null, null, null, null);
        }

        public static ScenarioWorldviewView live(WorldviewEntity worldview) {
            return new ScenarioWorldviewView(SOURCE_LIVE, worldview.getWorldviewId(),
                    worldview.getWorldviewTitle(), worldview.getWorldviewContent(),
                    worldview.getCreatorId(), worldview.getUpdatedAt());
        }

        public static ScenarioWorldviewView snapshot(ScenarioWorldviewSnapshotEntity snapshot) {
            return new ScenarioWorldviewView(SOURCE_SNAPSHOT, snapshot.getWorldviewId(),
                    snapshot.getWorldviewTitle(), snapshot.getWorldviewContent(),
                    snapshot.getCreatorId(), snapshot.getWorldviewUpdatedAt());
        }
    }
}
