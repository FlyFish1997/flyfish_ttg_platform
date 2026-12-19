package com.flyfish.prd.worldview;

import com.flyfish.prd.asset.DefaultAssets;

import java.time.LocalDateTime;

/**
 * 世界观模块的传输对象（D31，契约 §42.3）。
 *
 * 与项目其它 DTO 同一条纪律：**入参里没有 `creatorId`、没有 `status`**——创建人由服务端
 * 按当前登录用户填，状态由服务端决定；`worldviewId` 也绝不从请求体收。
 *
 * 视图字段与契约 §42.3 的冻结形状逐字一致（只增不减），契约 §63 起各加封面两项：
 * - {@link WorldviewView}：9 字段（§42.3 的 7 项 + §3.2 的封面 2 项）；
 * - {@link WorldviewShareView}：5 字段（**不含** `fromUserId` / `updatedAt`，这是契约的冻结形状）；
 * - {@link ScenarioWorldviewView}：6 字段，`source ∈ {NONE,LIVE,SNAPSHOT}`。
 *   它**不加**封面：它是「剧本读到的世界观正文 + 版本时间」，封面不属于那个视图（契约 §3.2 只点名 WorldviewView）。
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
            String worldviewContent,

            /**
             * 可选：封面地址（契约 §3.2）。`null` / 空白 = 用默认封面。
             * 列宽 500，与 `T_WORLDVIEW.cover_url` 一致。追加在末尾，既有调用点不用改。
             */
            @jakarta.validation.constraints.Size(max = 500) String coverUrl) {
    }

    /** 部分更新：只改 `title` / `content` / `coverUrl`，不动 `status` / `creatorId`（§42.4.1）。 */
    public record UpdateWorldviewRequest(
            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_TITLE_LENGTH)
            String worldviewTitle,

            @jakarta.validation.constraints.Size(max = WorldviewEntity.MAX_CONTENT_LENGTH)
            String worldviewContent,

            /**
             * 可选：封面地址（契约 §3.2）。**`null` = 不改**；
             * 空串 = 「清掉自定义封面、回到默认图」——它是另一个业务动作，所以不折成 null。
             */
            @jakarta.validation.constraints.Size(max = 500) String coverUrl) {
    }

    /**
     * 世界观视图。**三个列表（我创建的 / 授权给我的 / attachable）与详情共用这一份**。
     *
     * （契约 §3.2）在 `worldviewContent` 之后插入两项，与 `ScenarioView` 的封面两项**同位同口径**：
     * `coverUrl`（**生效值**，永不为 `null`）与 `coverIsDefault`（`true` = 没有自定义封面）。
     */
    public record WorldviewView(
            String worldviewId,
            String worldviewTitle,
            String worldviewContent,
            /** 封面**生效值**：自定义封面，或者服务端补上的默认封面地址（永不为 `null`）。 */
            String coverUrl,
            /** `true` = 这个世界观**没有**自定义封面，`coverUrl` 是默认图（契约 §3.2）。 */
            boolean coverIsDefault,
            String creatorId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /** AI 中心返回的世界观 ID；为空 = 尚未同步（追加在末尾，兼容既有字段顺序）。 */
            String aiCenterWorldviewId) {

        public static WorldviewView of(WorldviewEntity entity) {
            // 同 ScenarioView.of：默认图的补全靠读侧唯一实现，列里只存用户填的值
            String customCoverUrl = entity.getCoverUrl();
            return new WorldviewView(entity.getWorldviewId(), entity.getWorldviewTitle(),
                    entity.getWorldviewContent(),
                    DefaultAssets.worldviewCoverUrl(customCoverUrl),
                    DefaultAssets.isDefaultWorldviewCover(customCoverUrl),
                    entity.getCreatorId(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt(), entity.getAiCenterWorldviewId());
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
